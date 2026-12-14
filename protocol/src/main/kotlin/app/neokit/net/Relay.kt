package app.neokit.net

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Phone side: makes the real TCP connections and DNS lookups for the radio. Only reachable through
 * the authenticated bridge. Refuses the phone's own loopback/any address (the radio must not reach
 * services on the phone itself).
 */
class Relay(
    private val send: (ByteArray) -> Boolean,
    private val dnsServers: () -> List<InetAddress>,
    private val socketFactory: () -> Socket = { Socket() },
    private val allowLoopback: Boolean = false,      // tests only
) {
    private class Stream(val sock: Socket) {
        val writes = LinkedBlockingQueue<ByteArray>()
        @Volatile var closed = false
    }

    private val streams = ConcurrentHashMap<Int, Stream>()
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "relay").apply { isDaemon = true } }
    val bytesUp = AtomicLong()      // radio → internet
    val bytesDown = AtomicLong()    // internet → radio
    val opened = AtomicLong()
    val failed = AtomicLong()
    val active get() = streams.size
    var maxStreams = 96

    /** One binary frame from the radio (called on the bridge reader thread – never blocks). */
    fun onFrame(f: ByteArray) {
        if (f.size < 3) return
        val id = Mux.id(f)
        when (Mux.op(f)) {
            Mux.OPEN -> open(id, f)
            Mux.DATA -> streams[id]?.let { s -> bytesUp.addAndGet((f.size - 3).toLong()); s.writes.offer(Mux.body(f)) }
            Mux.SHUT -> streams[id]?.writes?.offer(SHUT)
            Mux.CLOSE -> close(id, notify = false)
            Mux.DNS_Q -> dns(id, Mux.body(f))
        }
    }

    private fun open(id: Int, f: ByteArray) {
        if (f.size != 9 || streams.containsKey(id)) { send(Mux.frame(Mux.FAIL, id)); return }
        val ip = InetAddress.getByAddress(f.copyOfRange(3, 7))
        val port = ((f[7].toInt() and 255) shl 8) or (f[8].toInt() and 255)
        if ((ip.isLoopbackAddress && !allowLoopback) || ip.isAnyLocalAddress || ip.isMulticastAddress || port == 0 || streams.size >= maxStreams) {
            failed.incrementAndGet(); send(Mux.frame(Mux.FAIL, id)); return
        }
        val s = Stream(socketFactory())
        streams[id] = s
        pool.execute {
            try {
                s.sock.tcpNoDelay = true
                s.sock.connect(InetSocketAddress(ip, port), 10_000)
                opened.incrementAndGet()
                send(Mux.frame(Mux.OPEN_OK, id))
                pool.execute { writer(id, s) }
                reader(id, s)
            } catch (e: IOException) {
                if (streams.remove(id) != null) { failed.incrementAndGet(); send(Mux.frame(Mux.FAIL, id)) }
                runCatching { s.sock.close() }
            }
        }
    }

    private fun reader(id: Int, s: Stream) {
        val buf = ByteArray(Mux.MAX_DATA)
        try {
            val inp = s.sock.getInputStream()
            while (!s.closed) {
                val n = inp.read(buf)
                if (n < 0) break
                bytesDown.addAndGet(n.toLong())
                if (!send(Mux.frame(Mux.DATA, id, buf, 0, n))) break
            }
        } catch (_: IOException) {}
        close(id, notify = true)
    }

    private fun writer(id: Int, s: Stream) {
        try {
            val out = s.sock.getOutputStream()
            while (!s.closed) {
                val b = s.writes.poll(30, TimeUnit.SECONDS) ?: continue
                if (b === SHUT) { s.sock.shutdownOutput(); continue }
                out.write(b)
            }
        } catch (_: Exception) { close(id, notify = true) }
    }

    private fun close(id: Int, notify: Boolean) {
        val s = streams.remove(id) ?: return
        s.closed = true
        runCatching { s.sock.close() }
        if (notify) send(Mux.frame(Mux.CLOSE, id))
    }

    private fun dns(id: Int, q: ByteArray) {
        if (q.size < 12 || q.size > 1500) return
        pool.execute {
            val servers = dnsServers().filterNot { it.isLoopbackAddress }.ifEmpty { listOf(InetAddress.getByName("1.1.1.1")) }
            for (srv in servers.take(2)) {
                try {
                    DatagramSocket().use { ds ->
                        ds.soTimeout = 3000
                        ds.send(DatagramPacket(q, q.size, srv, 53))
                        val r = ByteArray(4096)
                        val p = DatagramPacket(r, r.size)
                        ds.receive(p)
                        bytesDown.addAndGet(p.length.toLong())
                        send(Mux.frame(Mux.DNS_R, id, r, 0, p.length))
                        return@execute
                    }
                } catch (_: IOException) {}
            }
        }
    }

    /** Bridge gone: drop everything. */
    fun reset() { streams.keys.toList().forEach { close(it, notify = false) } }

    private companion object { val SHUT = ByteArray(0) }
}
