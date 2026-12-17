package app.neokit.glassdrive

import android.os.SystemClock
import app.neokit.core.AppLog
import app.neokit.core.Marks
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** One open byte stream to the phone. */
interface GdConn {
    val input: InputStream
    val output: OutputStream
    val kind: String
    val detail: String
    fun close()
}

class GdSocketConn(private val s: Socket, override val kind: String) : GdConn {
    init {
        s.tcpNoDelay = true
        s.receiveBufferSize = 512 * 1024
        s.sendBufferSize = 64 * 1024
        s.trafficClass = 0xB8
        s.soTimeout = 5_000
    }
    override val input: InputStream = BufferedInputStream(s.getInputStream(), 128 * 1024)
    override val output: OutputStream = s.getOutputStream()
    override val detail: String = s.inetAddress.hostAddress ?: "?"
    override fun close() { runCatching { s.close() } }
}

/**
 * Radio side of one GlassDrive connection: sends HELLO with the picture profile, checks the
 * phone's proof, then receives video and sends touch, keys and control. Pings every second both
 * ways; 5 s of silence ends the session (the phone reconnects by itself).
 */
class GdRadioSession(
    private val conn: GdConn,
    private val code: String?,
    @Volatile var profile: GdProfile,
    private val radioName: String,
    private val extra: Map<String, String>,
    val stats: GdStats,
    private val listener: Listener,
) {
    interface Listener {
        fun onReady(s: GdRadioSession)
        fun onConfig(s: GdRadioSession, data: ByteArray)
        fun onVideo(s: GdRadioSession, payload: ByteArray)
        fun onControl(s: GdRadioSession, m: Map<String, String>)
        fun onClosed(s: GdRadioSession, reason: String)
        fun onAudio(s: GdRadioSession, payload: ByteArray) {}
    }

    private val reader = GdReader(conn.input)
    private val writer = GdWriter(conn.output)
    private val out = Executors.newSingleThreadScheduledExecutor { Thread(it, "gd-radio-out").apply { isDaemon = true } }
    private val seq = AtomicInteger(0)
    private val touchSent = ConcurrentHashMap<Int, Long>()
    private val touchKind = ConcurrentHashMap<Int, Int>()
    @Volatile var open = true; private set
    /** Handshake done: before that, touches, keys and controls must not reach the phone (it expects AUTH first). */
    @Volatile var ready = false; private set
    val kind get() = conn.kind
    val detail get() = conn.detail

    fun run() {
        var reason = "closed"
        try {
            handshake()
            stats.connectedAt = SystemClock.elapsedRealtime()
            out.scheduleWithFixedDelay({ send(GdWire.PING, Ping.encode(SystemClock.elapsedRealtime())) }, 0, 1, TimeUnit.SECONDS)
            ready = true
            listener.onReady(this)
            while (open) dispatch(reader.read())
        } catch (e: EOFException) {
            reason = "Handy hat die Verbindung beendet"
        } catch (e: SocketTimeoutException) {
            reason = "Handy antwortet nicht (5 s)"
        } catch (e: GdProtocolException) {
            reason = e.message ?: "Protokollfehler"
        } catch (e: Exception) {
            if (open) reason = "${e.javaClass.simpleName}: ${e.message}"
        } finally {
            close()
            listener.onClosed(this, reason)
        }
    }

    private fun handshake() {
        val nonce = GdAuth.nonce()
        writer.write(GdWire.HELLO, GdHandshake.radioHello(radioName, nonce, profile, open = code == null, extra = extra))
        val f = reader.read()
        if (f.type != GdWire.HELLO) throw GdProtocolException("expected HELLO, got ${f.type}")
        val ph = Kv.decode(f.payload)
        val (ok, auth) = GdHandshake.radioCheck(code, nonce, ph)
        writer.write(GdWire.AUTH, auth)
        if (!ok) {
            val err = Kv.decode(auth)["err"]
            throw GdProtocolException(if (err == "code") "falscher Kopplungscode am Handy" else "Handy abgelehnt: $err")
        }
        stats.phone = ph - "mac" - "nonce"
        Marks.mark(Marks.M.GD_HANDSHAKE)
        AppLog.i("gd", "phone ${ph["maker"]} ${ph["name"]} Android ${ph["android"]} over ${conn.kind} ${conn.detail}")
    }

    private fun dispatch(f: GdFrame) {
        when (f.type) {
            GdWire.VIDEO_CONFIG -> listener.onConfig(this, f.payload)
            GdWire.VIDEO -> { stats.onFrameIn(f.payload.size); listener.onVideo(this, f.payload) }
            GdWire.AUDIO -> listener.onAudio(this, f.payload)
            GdWire.CONTROL -> {
                val m = Kv.decode(f.payload)
                when (m["t"]) {
                    "stream" -> stats.stream = m
                    "phonestats" -> stats.phoneStats = m
                    else -> listener.onControl(this, m)
                }
            }
            GdWire.PING -> send(GdWire.PONG, f.payload)
            GdWire.PONG -> if (f.payload.size >= 8) stats.rtt.add((SystemClock.elapsedRealtime() - Ping.time(f.payload)).toDouble())
            else -> {}
        }
    }

    /** Touch in picture coordinates (0..1); returns the sequence number. */
    fun sendTouch(action: Int, actionIndex: Int, ids: IntArray, xs: FloatArray, ys: FloatArray): Int {
        val s = seq.incrementAndGet()
        touchSent[s] = SystemClock.elapsedRealtimeNanos()
        touchKind[s] = action
        if (touchSent.size > 200) { val cut = s - 100; touchSent.keys.removeAll { it < cut }; touchKind.keys.removeAll { it < cut } }
        send(GdWire.TOUCH, Touch(s, action, actionIndex, ids, xs, ys).encode())
        return s
    }

    /** A frame answering touch [ack] is on screen: record the latency. */
    fun acked(ack: Int) {
        val t = touchSent.remove(ack) ?: return
        val kind = touchKind.remove(ack)
        val ms = (SystemClock.elapsedRealtimeNanos() - t) / 1e6
        if (kind == Touch.MOVE) stats.moveLatency.add(ms) else stats.latency.add(ms)
    }

    fun sendKey(code: Int, action: Int) = send(GdWire.KEY, KeyMsg.encode(code, action))

    fun sendControl(vararg pairs: Pair<String, Any?>) = send(GdWire.CONTROL, Kv.encode(*pairs))

    private fun send(type: Int, payload: ByteArray) {
        if (!open || !ready) return
        runCatching { out.execute { runCatching { writer.write(type, payload) }.onFailure { if (open) close() } } }
    }

    fun close() {
        if (!open) return
        open = false
        conn.close()
        out.shutdownNow()
    }
}
