package app.neokit.core

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import app.neokit.bridge.Bridge
import app.neokit.bridge.BridgeLink
import app.neokit.bridge.LinkStats
import app.neokit.bridge.Msg
import app.neokit.bridge.Pairing
import app.neokit.bridge.SecretStore
import app.neokit.bridge.Session
import app.neokit.bridge.Weather
import app.neokit.bridge.num
import java.util.UUID

/**
 * Phone bridge, radio side (Phase 11): RFCOMM server with own UUID, secure (paired devices only),
 * one phone at a time. Receives weather and phone status into caches; sends a coarse position
 * (≈1 km) only while the bridge is active and only to the paired phone.
 */
object BridgeService {
    @Volatile var connected = false; private set
    @Volatile var state = "aus"; private set
    @Volatile var pairCode: String? = null; private set
    @Volatile var peerName = ""; private set
    @Volatile var phoneStatus = ""; private set
    @Volatile var lastPositionSent = 0L; private set
    val stats = LinkStats()
    /** Network frames from the phone go to the VPN stack while it runs. */
    @Volatile var netHandler: ((ByteArray) -> Unit)? = null
    @Volatile var netShared = false; private set
    @Volatile var netInfo = "aus"; private set
    fun sendBin(b: ByteArray) = session.sendBin(b)

    /** Switch on/off at runtime (settings). */
    fun setNet(on: Boolean) {
        if (on) session.link?.sendData(Bridge.T.NET, mapOf("on" to true)) else { session.link?.sendData(Bridge.T.NET, mapOf("on" to false)); NetVpn.stop(ctx) }
    }

    private lateinit var ctx: Context
    private lateinit var settings: Settings
    private var thread: HandlerThread? = null
    private var h: Handler? = null
    @Volatile private var running = false
    @Volatile private var server: BluetoothServerSocket? = null
    @Volatile private var current: BluetoothSocket? = null
    private val session = Session(stats)
    private val pairing = Pairing()          // code + wrong attempts survive reconnects
    private var sentLat = Double.NaN
    private var sentLon = Double.NaN

    private val store = object : SecretStore {
        private val p get() = ctx.getSharedPreferences("bridge_secrets", Context.MODE_PRIVATE)
        override fun secret(peer: String) = p.getString(key(peer), null)?.let { KeyBox.open(it) }
        override fun save(peer: String, secret: ByteArray) { p.edit().clear().putString(key(peer), KeyBox.seal(secret)).commit() }
        private fun key(peer: String) = "peer_" + peer.hashCode().toUInt().toString(16)
    }

    fun init(c: Context, s: Settings) {
        ctx = c.applicationContext; settings = s
        if (s.radioId.isEmpty()) s.radioId = UUID.randomUUID().toString()
        if (s.bridgeEnabled) start()
    }

    fun hasPermission(c: Context) = Build.VERSION.SDK_INT < 31 || c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    fun paired() = ::ctx.isInitialized && ctx.getSharedPreferences("bridge_secrets", Context.MODE_PRIVATE).all.isNotEmpty()

    fun adapter(c: Context): BluetoothAdapter? = c.getSystemService(BluetoothManager::class.java)?.adapter

    @SuppressLint("MissingPermission")
    fun start() {
        if (running) return
        running = true
        val t = HandlerThread("neokit-bridge").apply { start() }
        thread = t; h = Handler(t.looper)
        Thread(::acceptLoop, "neokit-bridge-accept").start()
        h!!.post(tick)
    }

    fun stop() {
        running = false
        runCatching { server?.close() }; runCatching { current?.close() }
        h?.removeCallbacksAndMessages(null); thread?.quitSafely()
        connected = false; pairCode = null; state = "aus"
    }

    fun forget() {
        ctx.getSharedPreferences("bridge_secrets", Context.MODE_PRIVATE).edit().clear().commit()
        settings.bridgePhone = ""
        runCatching { current?.close() }
        AppLog.i("bridge", "Kopplung gelöscht")
    }

    @SuppressLint("MissingPermission")
    private fun acceptLoop() {
        var failures = 0
        while (running) {
            val a = adapter(ctx)
            val wait = when {
                a == null -> { state = "kein Bluetooth im Android-System"; 60_000L }
                !hasPermission(ctx) -> { state = "Bluetooth-Berechtigung fehlt"; 30_000L }
                !a.isEnabled -> { state = "Bluetooth aus"; 30_000L }
                else -> 0L
            }
            if (wait > 0) { sleep(wait); continue }
            try {
                val srv = a!!.listenUsingRfcommWithServiceRecord(Bridge.SERVICE_NAME, UUID.fromString(Bridge.UUID))
                server = srv
                if (!connected) state = "wartet auf Handy"
                failures = 0
                while (running) {
                    val sock = srv.accept()
                    val dev = sock.remoteDevice
                    val chosen = settings.bridgePhone
                    if (dev.bondState != BluetoothDevice.BOND_BONDED || (chosen.isNotEmpty() && !dev.address.equals(chosen, true))) {
                        AppLog.i("bridge", "fremdes Gerät abgelehnt")
                        runCatching { sock.close() }
                        continue
                    }
                    runCatching { current?.close() }   // newest connection wins (phone reconnected)
                    current = sock
                    Thread({ serve(sock) }, "neokit-bridge-session").start()
                }
            } catch (e: Exception) {
                if (!running) break
                failures++
                state = "Server-Fehler: ${e.javaClass.simpleName}"
                AppLog.w("bridge", "accept: ${e.javaClass.simpleName} ${e.message ?: ""}")
                sleep(minOf(60_000L, 2_000L * failures))
            } finally { runCatching { server?.close() } }
        }
    }

    @SuppressLint("MissingPermission")
    private fun serve(sock: BluetoothSocket) {
        val t0 = System.currentTimeMillis()
        val addr = sock.remoteDevice.address
        AppLog.i("bridge", "Handy verbunden (RFCOMM)")
        state = "Handy verbunden, Anmeldung …"
        session.onBinary = { f -> netHandler?.invoke(f) }
        session.run(sock.inputStream, sock.outputStream, t0, { sock.close() }) { send ->
            BridgeLink(BridgeLink.Role.RADIO, settings.radioId, "NeoKit " + Build.MODEL, store, send, System::currentTimeMillis, pairing = pairing, events = object : BridgeLink.Events {
                override fun needCode(peerName: String) {
                    pairCode = pairing.code
                    state = "Kopplung: Code am Handy eingeben"
                    AppLog.i("bridge", "Kopplungs-Code angezeigt")
                }
                override fun ready(peerId: String, peerName: String) {
                    connected = true; pairCode = null; this@BridgeService.peerName = peerName
                    if (settings.bridgePhone.isEmpty()) settings.bridgePhone = addr      // from now on only this phone
                    state = "verbunden mit $peerName"
                    AppLog.i("bridge", "Sitzung bestätigt")
                    sentLat = Double.NaN
                    h?.post { sendPosition() }
                    if (settings.netViaPhone) session.link?.sendData(Bridge.T.NET, mapOf("on" to true))
                }
                override fun message(m: Msg) { onMessage(m) }
                override fun closed(reason: String) {
                    netShared = false; NetVpn.stop(ctx)
                    connected = false
                    if (pairCode != null) pairCode = pairing.code
                    AppLog.i("bridge", "Sitzung beendet: $reason")
                }
            })
        }
        if (current === sock) { current = null; connected = false; if (running) state = "wartet auf Handy" }
    }

    private fun onMessage(m: Msg) {
        when (m.type) {
            Bridge.T.WEATHER -> Weather.from(m.data)?.let { WeatherCache.store(it, if (it.source == "Testdaten") "Handy (Testdaten)" else "Handy") }
                ?: AppLog.w("bridge", "Wetter unlesbar, verworfen")
            Bridge.T.PHONE_STATUS -> phoneStatus = buildString {
                m.data.num("battery")?.let { append("Akku ${it.toInt()} %") }
                if (m.data["charging"] == true) append(" (lädt)")
                (m.data["net"] as? String)?.let { append(" · $it") }
                (m.data["android"] as? String)?.let { append(" · Android $it") }
            }
            Bridge.T.NET -> {
                netShared = m.data["ok"] == true
                netInfo = if (netShared) "Handy teilt Internet" else "Handy teilt nicht: ${m.data["why"] ?: "?"}"
                AppLog.i("bridge", netInfo)
                applyNet()
            }
            else -> {}   // unknown types: ignored (newer phone app)
        }
    }

    /** Coarse position (0.01° ≈ 1 km): on connect, then after > 2 km or every 10 min. */
    private fun sendPosition() {
        if (!connected || !settings.bridgeEnabled) return
        val la = GpsMeter.lastLat ?: return
        val lo = GpsMeter.lastLon ?: return
        val now = System.currentTimeMillis()
        val far = sentLat.isNaN() || Math.abs(la - sentLat) + Math.abs(lo - sentLon) >= 0.02
        if (!far && now - lastPositionSent < 10 * 60_000) return
        if (session.link?.sendData(Bridge.T.POSITION, mapOf("lat" to la, "lon" to lo)) == true) {
            sentLat = la; sentLon = lo; lastPositionSent = now
        }
    }

    /** Radio's own internet (WiFi/LAN/mobile), not counting our VPN. */
    fun ownInternet(): Boolean {
        val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java) ?: return false
        @Suppress("DEPRECATION")
        return cm.allNetworks.any { n ->
            val c = cm.getNetworkCapabilities(n) ?: return@any false
            !c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) && c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }
    }

    /** VPN only while wanted, shared by the phone and the radio has no internet of its own. */
    private fun applyNet() {
        val want = netShared && settings.netViaPhone && !ownInternet()
        if (want && !NetVpn.running) NetVpn.start(ctx)
        if (!want && NetVpn.running) NetVpn.stop(ctx)
        if (netShared && settings.netViaPhone && !want) netInfo = "Radio hat eigenes Internet – Handy nicht nötig"
        else if (netShared) netInfo = "Handy teilt Internet"
    }

    private val tick = object : Runnable {
        override fun run() {
            if (connected) { sendPosition(); session.link?.ping(); applyNet() }
            h?.postDelayed(this, 30_000)
        }
    }

    fun statusText(): String = when {
        !::settings.isInitialized || !settings.bridgeEnabled -> "aus"
        connected -> "$state · RTT ${stats.lastRtt()} ms · ${phoneStatus.ifEmpty { "kein Status" }}"
        else -> state
    }

    fun capabilities(): String = if (::ctx.isInitialized) capabilities(ctx) else "—"

    /** For the transport report (11a): what this device's Bluetooth can do. */
    @SuppressLint("MissingPermission")
    fun capabilities(c: Context): String {
        val a = adapter(c) ?: return "kein BluetoothAdapter (Radio nutzt evtl. ein eigenes BT-Modul)"
        return buildString {
            append(if (a.isEnabled) "an" else "aus")
            append(" · BLE ${if (c.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) "ja" else "nein"}")
            append(" · BLE-Werbung ${runCatching { if (a.isMultipleAdvertisementSupported) "ja" else "nein" }.getOrDefault("?")}")
            append(" · Berechtigung ${if (hasPermission(c)) "ja" else "nein"}")
        }
    }

    private fun sleep(ms: Long) = try { Thread.sleep(ms) } catch (_: InterruptedException) {}
}
