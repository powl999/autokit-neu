package app.neokit.net

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** A fake app speaking TCP/IP into the stack; the relay makes real connections on this PC. */
class NetTest {
    private val app = byteArrayOf(10, 111, 0, 2)
    private val local = byteArrayOf(127, 0, 0, 1)
    private val tun = LinkedBlockingQueue<ByteArray>()

    private fun u16(b: ByteArray, o: Int) = ((b[o].toInt() and 255) shl 8) or (b[o + 1].toInt() and 255)
    private fun i32(b: ByteArray, o: Int) = (u16(b, o) shl 16) or u16(b, o + 2)

    private fun csum(b: ByteArray, o: Int, len: Int, init: Long): Int {
        var s = init; var i = 0
        while (i + 1 < len) { s += u16(b, o + i); i += 2 }
        if (i < len) s += (b[o + i].toInt() and 255) shl 8
        while (s ushr 16 != 0L) s = (s and 0xffff) + (s ushr 16)
        return s.toInt().inv() and 0xffff
    }

    /** Builds an IPv4/TCP packet from the app with valid checksums. */
    private fun tcp(dst: ByteArray, sport: Int, dport: Int, seq: Int, ack: Int, flags: Int, data: ByteArray = ByteArray(0)): ByteArray {
        val total = 40 + data.size
        val b = ByteArray(total)
        b[0] = 0x45; b[2] = (total ushr 8).toByte(); b[3] = total.toByte(); b[8] = 64; b[9] = 6
        System.arraycopy(app, 0, b, 12, 4); System.arraycopy(dst, 0, b, 16, 4)
        val ip = csum(b, 0, 20, 0); b[10] = (ip ushr 8).toByte(); b[11] = ip.toByte()
        b[20] = (sport ushr 8).toByte(); b[21] = sport.toByte(); b[22] = (dport ushr 8).toByte(); b[23] = dport.toByte()
        for (k in 0..3) { b[24 + k] = (seq ushr (24 - 8 * k)).toByte(); b[28 + k] = (ack ushr (24 - 8 * k)).toByte() }
        b[32] = 0x50; b[33] = flags.toByte(); b[34] = 0xff.toByte(); b[35] = 0xff.toByte()
        System.arraycopy(data, 0, b, 40, data.size)
        val ph = (u16(app, 0) + u16(app, 2) + u16(dst, 0) + u16(dst, 2) + 6 + 20 + data.size).toLong()
        val t = csum(b, 20, 20 + data.size, ph); b[36] = (t ushr 8).toByte(); b[37] = t.toByte()
        return b
    }

    private fun validTcp(p: ByteArray): Boolean {
        val len = p.size - 20
        val ph = (u16(p, 12) + u16(p, 14) + u16(p, 16) + u16(p, 18) + 6 + len).toLong()
        return csum(p, 0, 20, 0) == 0 && csum(p, 20, len, ph) == 0
    }

    private fun next(): ByteArray = tun.poll(5, TimeUnit.SECONDS) ?: error("nothing from the stack")

    @Test
    fun tcpThroughStackAndRelayToRealServer() {
        val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {      // echo, upper case
            server.accept().use { s ->
                val line = s.getInputStream().bufferedReader().readLine()
                s.getOutputStream().write((line.uppercase() + "\n").toByteArray()); s.getOutputStream().flush()
            }
        }
        lateinit var stack: TunStack
        val relay = Relay({ f -> stack.fromPhone(f); true }, { emptyList() }, allowLoopback = true)
        stack = TunStack({ tun += it }, { f -> relay.onFrame(f); true })

        val port = server.localPort
        stack.fromTun(tcp(local, 40000, port, 1000, 0, 0x02).let { it }, 40)       // SYN
        val synAck = next()
        assertTrue(validTcp(synAck))
        assertEquals(0x12, synAck[33].toInt() and 0x3f)                            // SYN+ACK after the relay connected
        assertEquals(1001, i32(synAck, 28))
        val srvSeq = i32(synAck, 24) + 1
        val msg = "hallo radio\n".toByteArray()
        val pkt = tcp(local, 40000, port, 1001, srvSeq, 0x18, msg)
        stack.fromTun(pkt, pkt.size)
        // ack for our data, then the answer, then FIN (server closed)
        val got = StringBuilder()
        var fin = false
        val end = System.currentTimeMillis() + 5000
        var ackFor = srvSeq
        while (!fin && System.currentTimeMillis() < end) {
            val p = tun.poll(1, TimeUnit.SECONDS) ?: continue
            assertTrue(validTcp(p))
            val dl = p.size - 40
            if (dl > 0) { got.append(String(p, 40, dl)); ackFor = i32(p, 24) + dl }
            if (p[33].toInt() and 0x01 != 0) { fin = true; ackFor = i32(p, 24) + dl + 1 }
        }
        assertEquals("HALLO RADIO\n", got.toString())
        assertTrue(fin)
        val last = tcp(local, 40000, port, 1001 + msg.size, ackFor, 0x11)          // our FIN+ACK
        stack.fromTun(last, last.size)
        val finalAck = next()
        assertEquals(0x10, finalAck[33].toInt() and 0x3f)
        assertEquals(0, stack.flowCount)
        assertTrue(relay.bytesDown.get() >= 12)
        server.close()
    }

    @Test
    fun bigAnswer() {
        val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {      // echo, upper case
            server.accept().use { s ->
                val line = s.getInputStream().bufferedReader().readLine()
                s.getOutputStream().write(ByteArray(50_000) { (it % 26 + 65).toByte() }); s.getOutputStream().flush()
            }
        }
        lateinit var stack: TunStack
        val relay = Relay({ f -> stack.fromPhone(f); true }, { emptyList() }, allowLoopback = true)
        stack = TunStack({ tun += it }, { f -> relay.onFrame(f); true })

        val port = server.localPort
        stack.fromTun(tcp(local, 40010, port, 1000, 0, 0x02).let { it }, 40)       // SYN
        val synAck = next()
        assertTrue(validTcp(synAck))
        assertEquals(0x12, synAck[33].toInt() and 0x3f)                            // SYN+ACK after the relay connected
        assertEquals(1001, i32(synAck, 28))
        val srvSeq = i32(synAck, 24) + 1
        val msg = "hallo radio\n".toByteArray()
        val pkt = tcp(local, 40010, port, 1001, srvSeq, 0x18, msg)
        stack.fromTun(pkt, pkt.size)
        // ack for our data, then the answer, then FIN (server closed)
        val got = StringBuilder()
        var fin = false
        val end = System.currentTimeMillis() + 5000
        var ackFor = srvSeq
        while (!fin && System.currentTimeMillis() < end) {
            val p = tun.poll(1, TimeUnit.SECONDS) ?: continue
            assertTrue(validTcp(p))
            val dl = p.size - 40
            if (dl > 0 && i32(p, 24) == ackFor) {
                got.append(String(p, 40, dl)); ackFor = i32(p, 24) + dl
                val a = tcp(local, 40010, port, 1001 + msg.size, ackFor, 0x10); stack.fromTun(a, a.size)   // the app acks
            }
            if (p[33].toInt() and 0x01 != 0) { fin = true; ackFor = i32(p, 24) + dl + 1 }
        }
        assertEquals(50_000, got.length)
        assertTrue(fin)
        val last = tcp(local, 40010, port, 1001 + msg.size, ackFor, 0x11)          // our FIN+ACK
        stack.fromTun(last, last.size)
        val finalAck = next()
        assertEquals(0x10, finalAck[33].toInt() and 0x3f)
        assertEquals(0, stack.flowCount)
        assertTrue(relay.bytesDown.get() >= 12)
        server.close()
    }

    @Test
    fun refusedTargetGetsReset() {
        lateinit var stack: TunStack
        val relay = Relay({ f -> stack.fromPhone(f); true }, { emptyList() })      // loopback not allowed
        stack = TunStack({ tun += it }, { f -> relay.onFrame(f); true })
        val syn = tcp(local, 40001, 80, 5, 0, 0x02)
        stack.fromTun(syn, syn.size)
        val rst = next()
        assertEquals(0x14, rst[33].toInt() and 0x3f)                               // RST+ACK
        assertEquals(0, stack.flowCount)
    }

    @Test
    fun dnsForwardedAsUdp() {
        val fakeDns = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            val buf = ByteArray(512); val p = DatagramPacket(buf, buf.size); fakeDns.receive(p)
            val answer = buf.copyOf(p.length).also { it[2] = 0x81.toByte() }             // flip to "response"
            fakeDns.send(DatagramPacket(answer, answer.size, p.socketAddress))
        }
        lateinit var stack: TunStack
        // the relay sends to port 53 – use a relay whose "server" list points to our fake on port 53? use a tiny shim instead:
        val replies = LinkedBlockingQueue<ByteArray>()
        stack = TunStack({ tun += it }, { f ->
            assertEquals(Mux.DNS_Q, Mux.op(f))
            val q = Mux.body(f)
            DatagramSocket().use { ds ->
                ds.soTimeout = 3000
                ds.send(DatagramPacket(q, q.size, fakeDns.localSocketAddress))
                val r = ByteArray(512); val p = DatagramPacket(r, r.size); ds.receive(p)
                replies += Mux.frame(Mux.DNS_R, Mux.id(f), r, 0, p.length)
            }
            true
        })
        val q = ByteArray(17) { it.toByte() }.also { it[2] = 1 }
        val udp = ByteArray(28 + q.size)
        udp[0] = 0x45; udp[3] = udp.size.toByte(); udp[8] = 64; udp[9] = 17
        System.arraycopy(app, 0, udp, 12, 4); udp[16] = 10; udp[17] = 111; udp[18] = 0; udp[19] = 1
        udp[20] = 0x9c.toByte(); udp[21] = 0x40; udp[23] = 53; udp[25] = (8 + q.size).toByte()
        System.arraycopy(q, 0, udp, 28, q.size)
        stack.fromTun(udp, udp.size)
        stack.fromPhone(assertNotNull(replies.poll(3, TimeUnit.SECONDS)))
        val r = next()
        assertEquals(17, r[9].toInt())
        assertEquals(53, u16(r, 20)); assertEquals(0x9c40, u16(r, 22))
        assertEquals(0x81, r[30].toInt() and 255)
        assertEquals(10, r[12].toInt()); assertEquals(111, r[13].toInt())                  // answer comes "from" the DNS address
        fakeDns.close()
    }
}

class AaaaTest {
    @Test
    fun ipv6QuestionsAnsweredLocally() {
        val tun = LinkedBlockingQueue<ByteArray>()
        var toPhone = 0
        val stack = TunStack({ tun += it }, { toPhone++; true })
        // query example.com AAAA
        val q = byteArrayOf(0x12, 0x34, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0, 7, 'e'.code.toByte(), 'x'.code.toByte(), 'a'.code.toByte(), 'm'.code.toByte(),
            'p'.code.toByte(), 'l'.code.toByte(), 'e'.code.toByte(), 3, 'c'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(), 0, 0, 28, 0, 1)
        val udp = ByteArray(28 + q.size)
        udp[0] = 0x45; udp[3] = udp.size.toByte(); udp[8] = 64; udp[9] = 17
        udp[12] = 10; udp[13] = 111; udp[15] = 2; udp[16] = 10; udp[17] = 111; udp[19] = 1
        udp[20] = 0x30; udp[21] = 0x39; udp[23] = 53; udp[25] = (8 + q.size).toByte()
        System.arraycopy(q, 0, udp, 28, q.size)
        stack.fromTun(udp, udp.size)
        val r = tun.poll(1, TimeUnit.SECONDS)!!
        assertEquals(0, toPhone)
        assertEquals(0x81, r[30].toInt() and 255)          // response flag
        assertEquals(0, r[34].toInt() + r[35].toInt())     // ANCOUNT 0
        // A query (type 1) goes to the phone
        q[q.size - 3] = 1
        System.arraycopy(q, 0, udp, 28, q.size)
        stack.fromTun(udp, udp.size)
        assertEquals(1, toPhone)
    }
}
