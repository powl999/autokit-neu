package app.neokit.bridge

import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Numbers for the transport test screen (both apps). Times in ms. */
class LinkStats {
    @Volatile var connects = 0
    @Volatile var drops = 0
    @Volatile var lastSetupMs = -1L          // socket attempt → READY
    @Volatile var readySince = 0L
    @Volatile var rx = 0L
    @Volatile var tx = 0L
    @Volatile var rxBytes = 0L
    @Volatile var txBytes = 0L
    @Volatile var heartbeats = 0
    @Volatile var maxGapMs = 0L              // longest silence while READY
    @Volatile var lastType = ""
    @Volatile var lastRxAt = 0L
    @Volatile var lastError = ""
    private val rtts = ArrayList<Long>()

    @Synchronized fun addRtt(ms: Long) { rtts += ms; if (rtts.size > 500) rtts.removeAt(0) }
    @Synchronized fun lastRtt(): Long = rtts.lastOrNull() ?: -1
    @Synchronized fun rttText(): String =
        if (rtts.isEmpty()) "—" else "n=${rtts.size}  min ${rtts.min()}  Ø ${rtts.average().toLong()}  max ${rtts.max()} ms"
    @Synchronized fun reset() { rtts.clear(); connects = 0; drops = 0; lastSetupMs = -1; heartbeats = 0; maxGapMs = 0; rx = 0; tx = 0; rxBytes = 0; txBytes = 0 }
}

/**
 * Runs one bridge connection over any byte stream (RFCOMM socket, test pipe): reads frames on the
 * calling thread, ticks the link once a second on a helper thread, keeps [stats]. Returns when the
 * connection is over; [closeTransport] is called to unblock the reader when the link closes itself.
 */
class Session(private val stats: LinkStats, private val now: () -> Long = System::currentTimeMillis) {
    @Volatile var link: BridgeLink? = null; private set

    fun run(inp: InputStream, out: OutputStream, startedAt: Long, closeTransport: () -> Unit, build: (send: (Msg) -> Unit) -> BridgeLink) {
        val o = BufferedOutputStream(out)
        val l = build { m -> val n = Frames.write(o, m); stats.tx++; stats.txBytes += n }
        link = l
        stats.connects++
        val ticker = Thread({
            try { while (l.state != BridgeLink.State.CLOSED) { Thread.sleep(1000); l.tick() } } catch (_: InterruptedException) {}
            runCatching { closeTransport() }
        }, "bridge-tick").apply { isDaemon = true }
        ticker.start()
        var wasReady = false
        try {
            l.start()
            var prev = now()
            while (l.state != BridgeLink.State.CLOSED) {
                val m = Frames.read(inp)
                val t = now()
                if (l.state == BridgeLink.State.READY) stats.maxGapMs = maxOf(stats.maxGapMs, t - prev)
                prev = t
                stats.rx++; stats.lastRxAt = t
                if (m != null) { stats.lastType = m.type; stats.rxBytes += m.encode().size + 4; if (m.type == Bridge.T.HEARTBEAT) stats.heartbeats++ }
                l.receive(m)
                if (m?.type == Bridge.T.PONG && l.lastRttMs >= 0) stats.addRtt(l.lastRttMs)
                if (!wasReady && l.state == BridgeLink.State.READY) { wasReady = true; stats.readySince = t; stats.lastSetupMs = t - startedAt }
            }
        } catch (e: IOException) {
            stats.lastError = e.message ?: "IOException"
            l.close("Verbindung getrennt (${e.message})")
        } finally {
            if (wasReady) stats.drops++
            stats.readySince = 0
            ticker.interrupt()
            link = null
        }
    }
}
