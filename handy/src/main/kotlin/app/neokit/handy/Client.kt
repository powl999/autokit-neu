package app.neokit.handy

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.Build
import app.neokit.bridge.Backoff
import app.neokit.bridge.Bridge
import app.neokit.bridge.BridgeLink
import app.neokit.bridge.LinkStats
import app.neokit.bridge.Msg
import app.neokit.bridge.Session
import java.util.UUID

/**
 * RFCOMM client: connects to the chosen radio (must be paired in Android), runs the bridge session,
 * reconnects with growing pauses. While the companion-device presence says the radio is away it waits
 * instead of trying every 30 s (battery).
 */
class Client(private val ctx: Context, private val prefs: Prefs, private val events: BridgeLink.Events) {
    val stats = LinkStats()
    @Volatile var state = "aus"; private set
    @Volatile private var running = false
    @Volatile private var socket: BluetoothSocket? = null
    private val session = Session(stats)
    private val backoff = Backoff()
    private var thread: Thread? = null
    private val lock = Object()
    @Volatile var pendingCode: String? = null
    @Volatile var needCode = false; private set

    val link get() = session.link
    fun sendBin(b: ByteArray) = session.sendBin(b)
    var onBinary: ((ByteArray) -> Unit)?
        get() = session.onBinary
        set(v) { session.onBinary = v }
    val ready get() = session.link?.state == BridgeLink.State.READY

    fun start() {
        if (running) return
        running = true
        thread = Thread(::loop, "bridge-client").apply { start() }
    }

    fun stop() {
        running = false
        runCatching { socket?.close() }
        wake()
        state = "aus"
    }

    /** Something changed (radio present again, new radio chosen): try now. */
    fun wake() { backoff.reset(); synchronized(lock) { lock.notifyAll() } }

    fun submitCode(code: String) { pendingCode = code; session.link?.submitCode(code) }

    /** Transport test: drop the connection on purpose and measure until it is READY again. */
    fun dropForTest() { runCatching { socket?.close() } ; wake() }

    @SuppressLint("MissingPermission")
    private fun loop() {
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter
        while (running) {
            val addr = prefs.radioAddress
            when {
                adapter == null -> { state = "kein Bluetooth"; pause(60_000); continue }
                !adapter.isEnabled -> { state = "Bluetooth aus"; pause(30_000); continue }
                addr.isEmpty() -> { state = "kein Radio gewählt"; pause(60_000); continue }
                Presence.radioAway -> { state = "Radio nicht in Reichweite (warte)"; pause(5 * 60_000); continue }
            }
            val t0 = System.currentTimeMillis()
            state = "verbinde …"
            try {
                val s = adapter!!.getRemoteDevice(addr).createRfcommSocketToServiceRecord(UUID.fromString(Bridge.UUID))
                socket = s
                s.connect()
                state = "verbunden, Anmeldung …"
                BLog.i("RFCOMM verbunden nach ${System.currentTimeMillis() - t0} ms")
                session.run(s.inputStream, s.outputStream, t0, { s.close() }) { send ->
                    BridgeLink(BridgeLink.Role.PHONE, prefs.myId, Build.MANUFACTURER + " " + Build.MODEL, prefs, send, System::currentTimeMillis, object : BridgeLink.Events by events {
                        override fun needCode(peerName: String) { needCode = true; state = "Kopplungs-Code nötig"; events.needCode(peerName) }
                        override fun ready(peerId: String, peerName: String) {
                            needCode = false; pendingCode = null; backoff.reset(); state = "bereit ($peerName)"; events.ready(peerId, peerName)
                        }
                        override fun closed(reason: String) { BLog.i("Sitzung beendet: $reason"); events.closed(reason) }
                    }).also { it.code = pendingCode }
                }
            } catch (e: Exception) {
                stats.lastError = e.message ?: e.javaClass.simpleName
                BLog.i("Verbindung fehlgeschlagen: ${e.javaClass.simpleName} ${e.message ?: ""}")
            } finally {
                runCatching { socket?.close() }
                socket = null
            }
            if (!running) break
            val wait = if (needCode) 3_000L else backoff.next()
            state = "getrennt, neuer Versuch in ${wait / 1000} s"
            pause(wait)
        }
    }

    private fun pause(ms: Long) { synchronized(lock) { if (running) lock.wait(ms) } }
}
