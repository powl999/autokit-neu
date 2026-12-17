package app.neokit.glassdrive

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import app.neokit.ui.MainActivity
import app.neokit.logic.GdMode
import android.content.pm.ServiceInfo
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Surface
import app.neokit.NeoKitApp
import app.neokit.R
import app.neokit.core.AppLog
import app.neokit.core.Marks
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketException
import kotlin.concurrent.thread

/**
 * GlassDrive receiver service: waits for the phone (TCP on [GdWire.PORT] over Wi-Fi Direct or any
 * WLAN; USB accessory in [GdUsb]), runs one [GdRadioSession] at a time and feeds the video into the
 * page's Surface. Runs while GlassDrive mode is on, so the phone stays connected when the page is
 * not in front (the phone then pauses its picture).
 */
class GdService : Service(), GdRadioSession.Listener {
    enum class State { OFF, WAITING, HANDSHAKE, STREAMING }

    private val main = Handler(Looper.getMainLooper())
    private val app get() = application as NeoKitApp
    private var server: ServerSocket? = null
    @Volatile private var running = false
    @Volatile var session: GdRadioSession? = null; private set
    private var group: P2pGroup? = null
    private var nsd: NsdManager.RegistrationListener? = null
    val stats = GdStats()

    // picture
    @Volatile private var surface: Surface? = null
    @Volatile private var decoder: GdDecoder? = null
    @Volatile private var lastConfig: ByteArray? = null
    @Volatile private var waitKey = true
    private val decoderLock = Any()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        foreground()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        // Android Auto mode: the receiver stays off so it cannot take the phone's Wi-Fi.
        if (!GdModes.receiver(this)) {
            AppLog.i("gd", "service start refused: Android Auto mode")
            stopSelf()
            return START_NOT_STICKY
        }
        foreground()
        if (!running) startServer()
        return START_STICKY
    }

    private fun foreground() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) nm.createNotificationChannel(NotificationChannel(CHANNEL, "GlassDrive", NotificationManager.IMPORTANCE_LOW))
        val pi = PendingIntent.getActivity(this, 0, Intent(this, GlassDriveActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_notif).setContentTitle("GlassDrive")
            .setContentText(stateText()).setContentIntent(pi).setOngoing(true).build()
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE) else startForeground(NOTIF_ID, n)
        } catch (e: Exception) { AppLog.w("gd", "startForeground refused", e) }
    }

    // ------------------------------------------------------------------ server

    /** Wi-Fi without power save while GlassDrive runs: buffered packets cost a touch answer hundreds of ms. */
    private var wifiLocks: List<android.net.wifi.WifiManager.WifiLock> = emptyList()

    private fun holdWifi() {
        val wm = applicationContext.getSystemService(android.net.wifi.WifiManager::class.java) ?: return
        wifiLocks = runCatching {
            @Suppress("DEPRECATION")
            listOf(android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY, android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF).map { mode ->
                wm.createWifiLock(mode, "NeoKit:glassdrive-$mode").apply { setReferenceCounted(false); acquire() }
            }
        }.getOrDefault(emptyList())
    }

    private fun startServer() {
        running = true
        holdWifi()
        val s = app.settings
        if (s.gdCode.isEmpty()) s.gdCode = PairCode.generate()
        setState(State.WAITING, "wartet auf das Handy")
        // 12g: from here the clock runs to the first picture on screen ("ignition -> picture").
        Marks.mark(Marks.M.GD_SERVER_UP)
        if (s.gdP2p) group = P2pGroup(this) { notifyListeners() }.also { it.start(s.gdCode, s.gdBand) }
        thread(name = "gd-server", isDaemon = true) { acceptLoop() }
        // cable: phone on the radio's USB port (only while this service runs = GlassDrive mode)
        usbLink = GdUsb(this) { conn ->
            session?.let { AppLog.i("gd", "USB replaces the current connection"); it.close() }
            runSession(conn)
        }.also { it.start() }
    }

    private var usbLink: GdUsb? = null

    /** Called from the USB attach intent of the main activity, so a plugged-in phone is seen at once. */
    fun usbAttached() = usbLink?.scan()

    private fun acceptLoop() {
        try {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(GdWire.PORT))
            server = ss
            AppLog.i("gd", "listening on ${GdWire.PORT}")
            registerNsd()
            while (running) {
                val sock = ss.accept()
                // The current session is replaced only once the new one has logged in (onReady):
                // a phone probing WLAN and Wi-Fi Direct at once must not kill its own working link.
                val kind = when {
                    sock.inetAddress.isLoopbackAddress -> "adb"
                    sock.localAddress.hostAddress?.startsWith("192.168.49.") == true -> "Wi-Fi Direct"
                    else -> "WLAN"
                }
                thread(name = "gd-session", isDaemon = true) { runSession(GdSocketConn(sock, kind)) }
            }
        } catch (e: SocketException) {
            if (running) AppLog.w("gd", "server stopped", e)
        } catch (e: Exception) {
            AppLog.e("gd", "server failed", e)
            setState(State.WAITING, "Server-Fehler: ${e.message}")
        }
    }

    fun runSession(conn: GdConn) {
        val s = app.settings
        if (session == null) {
            stats.reset()
            Marks.resetGlassDrive()   // a reconnect measures its own handshake -> picture again
            setState(State.HANDSHAKE, "${conn.kind}: Anmeldung")
        }
        val sess = GdRadioSession(conn, s.gdCode.ifEmpty { null }, currentProfile(), radioName(), radioExtra(), stats, this)
        sess.run()
    }

    private fun radioName() = "${Build.MANUFACTURER} ${Build.MODEL}".trim()

    private fun radioExtra() = mapOf(
        "sdk" to "${Build.VERSION.SDK_INT}",
        "dec" to (decoder?.name ?: GdDecoder.hardwareDecoders().firstOrNull() ?: ""),
        "visible" to if (surface != null) "1" else "0",
        "night" to if (app.night()) "1" else "0",
        "audio" to "1",   // plays the phone's music sent over the link (GdAudio)
    )

    private fun registerNsd() {
        val nm = getSystemService(NsdManager::class.java) ?: return
        val info = NsdServiceInfo().apply { serviceName = "GlassDrive ${Build.MODEL}"; serviceType = "_glassdrive._tcp"; port = GdWire.PORT }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) { AppLog.i("gd", "nsd registered ${i.serviceName}") }
            override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) { AppLog.w("gd", "nsd failed $e") }
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
        }
        runCatching { nm.registerService(info, NsdManager.PROTOCOL_DNS_SD, l); nsd = l }
    }

    // ------------------------------------------------------------------ picture

    /** Profile = the page's picture area in pixels and the radio's density (scaled by the user setting). */
    fun currentProfile(): GdProfile {
        val s = app.settings
        val w = if (pageW > 0) pageW else s.gdLastW
        val h = if (pageH > 0) pageH else s.gdLastH
        val dm = resources.displayMetrics
        val ww = if (w > 0) w else maxOf(dm.widthPixels, dm.heightPixels)
        val hh = if (h > 0) h else minOf(dm.widthPixels, dm.heightPixels)
        val dpi = (dm.densityDpi * s.gdScale / 100f).toInt()
        return GdProfile(ww and 1.inv(), hh and 1.inv(), dpi, 30, s.gdMaxKbps)
    }

    @Volatile private var pageW = 0
    @Volatile private var pageH = 0

    /** The page's SurfaceView is ready (or changed size). */
    fun attachSurface(sf: Surface, w: Int, h: Int) {
        pageW = w; pageH = h
        app.settings.gdLastW = w; app.settings.gdLastH = h
        synchronized(decoderLock) {
            if (surface !== sf) { decoder?.release(); decoder = null }
            surface = sf
        }
        val sess = session ?: return
        val p = currentProfile()
        if (p != sess.profile) { sess.profile = p; sess.sendControl(*(p.toKv().map { it.key to it.value } + ("t" to "profile")).toTypedArray()) }
        sess.sendControl("t" to "visible", "v" to 1)
        waitKey = true
        lastConfig?.let { ensureDecoder(it) }
        sess.sendControl("t" to "keyframe")
    }

    fun detachSurface() {
        synchronized(decoderLock) { decoder?.release(); decoder = null; surface = null }
        session?.sendControl("t" to "visible", "v" to 0)
    }

    private fun ensureDecoder(config: ByteArray) {
        synchronized(decoderLock) {
            val sf = surface ?: return
            if (decoder != null) return
            val p = session?.profile ?: currentProfile()
            val d = runCatching {
                GdDecoder(sf, p.width, p.height, p.fps, app.settings.gdDecoder) { _, ack, ms -> onShown(ack, ms) }
            }.getOrElse { AppLog.e("gd", "decoder failed", it); setState(state, "Decoder-Fehler: ${it.message}"); return }
            decoder = d
            stats.decoderName = d.name; stats.decoderLowLatency = d.lowLatency
            d.queue(config, 0, config.size, 0, true, 0)
            waitKey = true
        }
    }

    private fun onShown(ack: Int, decodeMs: Double) {
        stats.onShown()
        // 12g: the first decoded frame is "the picture is up" — the end of ignition -> first picture.
        if (stats.framesShown == 1L) {
            Marks.mark(Marks.M.GD_FIRST_PICTURE)
            val p = Marks.get(Marks.M.PROCESS_START); val s = Marks.get(Marks.M.GD_SERVER_UP)
            AppLog.i("gd", "erstes Bild: ${Marks.get(Marks.M.GD_FIRST_PICTURE) - p} ms ab Prozessstart" +
                (if (s >= 0) ", ${Marks.get(Marks.M.GD_FIRST_PICTURE) - s} ms ab Empfänger" else ""))
        }
        stats.decode.add(decodeMs)
        if (ack != 0) session?.acked(ack)
        if (state != State.STREAMING) {
            setState(State.STREAMING, session?.kind ?: "")
            main.post { GdModes.won(this, GdMode.WIN_GD) }   // Automatik: this phone wins
        }
    }

    override fun onReady(s: GdRadioSession) {
        val old = session
        session = s
        if (old != null && old !== s) {
            AppLog.i("gd", "new connection (${s.kind}) replaces the old one (${old.kind})")
            old.close()
            synchronized(decoderLock) { decoder?.release(); decoder = null }
            lastConfig = null
        }
        setState(State.HANDSHAKE, "${s.kind}: verbunden, warte auf Bild")
        // Automatik: the phone logged in - it wins now; the page (and with it the picture request)
        // only exists once GlassDrive is the picture, so waiting for the first frame would deadlock
        main.post { GdModes.won(this, GdMode.WIN_GD) }
        sendState()
        main.postDelayed(object : Runnable {
            override fun run() {
                if (session !== s || !s.open) return
                AppLog.i("gd", "stats: " + stats.summary().take(4).joinToString(" | "))
                main.postDelayed(this, 10_000)
            }
        }, 10_000)
    }

    override fun onConfig(s: GdRadioSession, data: ByteArray) {
        lastConfig = data
        synchronized(decoderLock) { decoder?.release(); decoder = null }
        ensureDecoder(data)
    }

    override fun onVideo(s: GdRadioSession, payload: ByteArray) {
        val key = Video.isKey(payload)
        val d = decoder
        if (d == null) { if (surface != null && lastConfig == null) s.sendControl("t" to "keyframe"); return }
        if (waitKey && !key) return
        waitKey = false
        if (!d.queue(payload, Video.HEADER, payload.size - Video.HEADER, Video.pts(payload), false, Video.ack(payload))) {
            stats.decoderDrops++
            waitKey = true
            s.sendControl("t" to "keyframe")
        }
    }

    private val audio by lazy { GdAudio(this) }

    override fun onAudio(s: GdRadioSession, payload: ByteArray) = audio.frame(payload)

    override fun onControl(s: GdRadioSession, m: Map<String, String>) {
        when (m["t"]) {
            "audio" -> { audio.start(m["rate"]?.toIntOrNull() ?: 48000, m["ch"]?.toIntOrNull() ?: 2); return }
            "audioStop" -> { audio.stop(); return }
        }
        main.post {
            // the phone's "radio" button (like AA's exit button): show NeoKit's own launcher
            // (speed, apps, sound); the stream keeps running and comes back with page 0
            if (m["t"] == "radioHome") runCatching {
                startActivity(Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    .putExtra(MainActivity.EXTRA_PAGE, 1))
            }.onFailure { AppLog.w("gd", "radio home failed", it) }
            controlListeners.toList().forEach { it(m) }
        }
    }

    override fun onClosed(s: GdRadioSession, reason: String) {
        audio.stop()
        AppLog.i("gd", "session closed: $reason")
        stats.summary().forEach { AppLog.i("gd", "stats: $it") }
        if (session === s) {
            session = null
            synchronized(decoderLock) { decoder?.release(); decoder = null }
            lastConfig = null
            setState(State.WAITING, reason)
            main.post { GdModes.lost(this, GdMode.WIN_GD) }
        }
    }

    /** Driving / night state for the phone (message text policy, light/dark). */
    fun sendState() {
        val d = app.drivingNow()
        session?.sendControl("t" to "state", "driving" to (if (d == null) "" else if (d) "1" else "0"), "night" to if (app.night()) "1" else "0")
    }

    fun sendKey(code: Int, action: Int) = session?.sendKey(code, action)

    // ------------------------------------------------------------------ state

    @Volatile var state = State.OFF; private set
    @Volatile var detail = ""; private set
    private val listeners = mutableListOf<() -> Unit>()
    private val controlListeners = mutableListOf<(Map<String, String>) -> Unit>()

    private fun setState(s: State, d: String) { state = s; detail = d; notifyListeners() }
    private fun notifyListeners() = main.post { listeners.toList().forEach { it() } }

    fun observe(l: () -> Unit): () -> Unit { main.post { listeners += l }; return { main.post { listeners -= l } } }
    fun onControl(l: (Map<String, String>) -> Unit): () -> Unit { controlListeners += l; return { controlListeners -= l } }

    val groupState get() = group?.state ?: "aus"

    fun stateText() = when (state) {
        State.OFF -> "aus"
        State.WAITING -> "Wartet auf das Handy"
        State.HANDSHAKE -> "Verbindet …"
        State.STREAMING -> "Verbunden"
    }

    override fun onDestroy() {
        running = false
        wifiLocks.forEach { runCatching { it.release() } }; wifiLocks = emptyList()
        runCatching { server?.close() }
        session?.close()
        synchronized(decoderLock) { decoder?.release(); decoder = null }
        group?.stop()
        usbLink?.stop()
        nsd?.let { l -> runCatching { getSystemService(NsdManager::class.java).unregisterService(l) } }
        setState(State.OFF, "")
        instance = null
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "app.neokit.gd.STOP"
        private const val CHANNEL = "glassdrive"
        private const val NOTIF_ID = 7
        @Volatile var instance: GdService? = null; private set

        fun start(ctx: Context) {
            runCatching { ctx.startForegroundService(Intent(ctx, GdService::class.java)) }
                .onFailure { AppLog.w("gd", "service start refused", it) }
        }

        /** Open the receiver page (used by [GdModes] when GlassDrive becomes the wanted picture). */
        fun openPage(ctx: Context) {
            runCatching { ctx.startActivity(Intent(ctx, GlassDriveActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                .onFailure { AppLog.w("gd", "page could not be opened", it) }
        }

        fun stop(ctx: Context) {
            runCatching { ctx.startService(Intent(ctx, GdService::class.java).setAction(ACTION_STOP)) }
        }
    }
}
