package app.neokit.link

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.ImageFormat
import android.hardware.usb.UsbManager
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.view.Surface
import app.neokit.NeoKitApp
import app.neokit.R
import app.neokit.audio.AudioTrackSink
import app.neokit.audio.MicCapture
import app.neokit.core.AppLog
import app.neokit.core.Marks
import app.neokit.glassdrive.GdModes
import app.neokit.logic.GdMode
import app.neokit.input.KeyRouter
import app.neokit.protocol.AudioCmd
import app.neokit.ui.Lang
import app.neokit.protocol.Cmd
import app.neokit.protocol.DongleFile
import app.neokit.protocol.DongleMessage
import app.neokit.protocol.InitSequence
import app.neokit.protocol.LinkStateMachine
import app.neokit.protocol.LinkStateMachine.Effect
import app.neokit.protocol.LinkStateMachine.Event
import app.neokit.protocol.LinkStateMachine.State
import app.neokit.protocol.MsgType
import app.neokit.protocol.Outgoing
import app.neokit.protocol.PhoneConnectPolicy
import app.neokit.protocol.SessionConfig
import app.neokit.protocol.StallPolicy
import app.neokit.protocol.describe
import app.neokit.ui.MainActivity
import app.neokit.ui.Night

/**
 * Foreground service that owns the dongle link: auto-connect, reconnect with backoff, session start,
 * microphone, audio fallback sinks and key/touch forwarding. All link logic runs on one thread ("link").
 */
class LinkService : Service(), NativeLink.Listener {

    companion object {
        @Volatile var instance: LinkService? = null
            private set
        /** Surface of the visible MainActivity, also when it appeared before the service existed. */
        @Volatile var pendingSurface: Surface? = null

        /** Localized state line; uses the caller's (language-wrapped) context. */
        fun stateText(ctx: Context, s: State): String = when (s) {
            State.Stopped -> ctx.getString(R.string.state_stopped)
            State.NoDongle -> ctx.getString(R.string.state_no_dongle)
            State.NeedPermission -> ctx.getString(R.string.state_permission)
            State.Opening, State.Starting -> ctx.getString(R.string.state_starting)
            State.WaitingForPhone -> ctx.getString(R.string.state_waiting_phone)
            is State.PhoneConnected -> ctx.getString(R.string.state_phone_connected)
            is State.Streaming -> ctx.getString(R.string.state_streaming)
            is State.Backoff -> ctx.getString(R.string.state_backoff, s.attempt, s.reason)
        }
        private const val NOTIF_ID = 1
        private const val CHANNEL = "link"
        /**
         * Host absence for a dongle reset. The dongle drops off USB after ~9 s, but that alone is not
         * enough: after 15 s it answered deviceNotFound six times (12.12. 15:11); ~29 s worked.
         */
        const val DONGLE_RESET_HOLD_MS = 30_000L
        /** No picture this long after the phone plugged (StallPolicy) = stalled. */
        const val STALL_MS = 30_000L
        /** Test hook (debug builds): shorter stall time for this process. */
        @Volatile var debugStallMs = 0L

        fun start(ctx: Context, reason: String) {
            val i = Intent(ctx, LinkService::class.java).putExtra("reason", reason)
            try {
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
            } catch (e: Exception) {
                AppLog.w("link", "service start refused ($reason)", e)
            }
        }

        /**
         * Stop the dongle link so it cannot pull the phone's Wi-Fi while GlassDrive streams.
         * The service is not sticky-restarted: [onDestroy] posts Stop and drops the instance.
         */
        fun stop(ctx: Context) {
            val i = Intent(ctx, LinkService::class.java).putExtra("reason", "mode")
            try {
                ctx.stopService(i)
            } catch (e: Exception) {
                AppLog.w("link", "service stop refused", e)
            }
        }
    }

    private val app get() = application as NeoKitApp
    private lateinit var linkThread: HandlerThread
    private lateinit var h: Handler
    private lateinit var tx: Handler
    private lateinit var sm: LinkStateMachine
    private var transport: Transport? = null
    private val usbTransport by lazy { UsbTransport(this) }
    private val connectPolicy = PhoneConnectPolicy()
    private val stallPolicy = StallPolicy()
    private var connectTimer: Runnable? = null
    private var stallTimer: Runnable? = null
    private var pairTimer: Runnable? = null
    private var permissionPending = false
    private val sinks = arrayOfNulls<AudioTrackSink>(5)
    private var mic: MicCapture? = null
    private var micWanted = false
    private var placeholder: ImageReader? = null
    @Volatile private var uiSurface: Surface? = null
    private var lastSession: SessionConfig? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Lang.wrap(base))

    override fun onCreate() {
        super.onCreate()
        instance = this
        Marks.mark(Marks.M.SERVICE_START)
        startAsForeground(withMic = false)
        linkThread = HandlerThread("link").apply { start() }
        h = Handler(linkThread.looper)
        tx = Handler(HandlerThread("link-tx").apply { start() }.looper)
        val silence = app.settings.silenceTimeoutS * 1000L
        sm = LinkStateMachine({ SystemClock.elapsedRealtime() }, silenceTimeoutMs = silence)
        NativeLink.listener = this
        uiSurface = pendingSurface
        val f = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(UsbTransport.ACTION_PERMISSION)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        // not exported: USB attach/detach + SCREEN_ON are protected system broadcasts, the permission result comes via our own PendingIntent
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED) else @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(receiver, f)
        applyAudioSettings()
        applyVideoSettings()
        KeyRouter.attach(this)
        Night.addListener(nightListener)
        h.post { dispatch(Event.Start) }
        AppLog.i("link", "service created, transport=${app.settings.transport}, native=${NativeLink.loaded}")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val reason = intent?.getStringExtra("reason") ?: "restart"
        // GlassDrive mode: the dongle stays away, it would take the phone's Wi-Fi (docs/transport.md).
        if (!GdModes.dongle(this)) {
            AppLog.i("link", "start skipped ($reason): GlassDrive mode")
            stopSelf()
            return START_NOT_STICKY
        }
        AppLog.i("link", "start command: $reason")
        if (reason == "attach") h.post { dispatch(Event.DongleAttached) }
        return START_STICKY
    }

    override fun onDestroy() {
        Night.removeListener(nightListener)
        KeyRouter.detach()
        runCatching { unregisterReceiver(receiver) }
        h.post { dispatch(Event.Stop) }
        h.post {
            NativeLink.listener = null
            linkThread.quitSafely()
        }
        tx.looper.quitSafely()
        placeholder?.close()
        instance = null
        super.onDestroy()
    }

    // ---------------------------------------------------------------- foreground
    private fun startAsForeground(withMic: Boolean) {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW))
        }
        val n = buildNotification(getString(R.string.state_starting))
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                if (withMic) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                startForeground(NOTIF_ID, n, type)
            } else if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(NOTIF_ID, n)
            }
        } catch (e: Exception) {
            // e.g. microphone type refused while in background: keep the plain connectedDevice FGS
            AppLog.w("link", "startForeground(mic=$withMic) refused", e)
            if (withMic) startAsForeground(false)
        }
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else @Suppress("DEPRECATION") Notification.Builder(this)
        return b.setSmallIcon(R.drawable.ic_notif).setContentTitle(lctx().getString(R.string.app_name)).setContentText(text)
            .setContentIntent(pi).setOngoing(true).setOnlyAlertOnce(true).build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
    }

    // ---------------------------------------------------------------- state machine
    private val events = ArrayDeque<Event>()
    private var dispatching = false

    /** Events raised while effects run are queued, so effects always see a consistent state. */
    private fun dispatch(e: Event) {
        events.addLast(e)
        if (dispatching) return
        dispatching = true
        try {
            while (events.isNotEmpty()) sm.handle(events.removeFirst()).forEach { run(it) }
        } finally {
            dispatching = false
        }
    }

    private fun run(fx: Effect) {
        when (fx) {
            Effect.FindDongle -> {
                val t = chooseTransport()
                transport = t
                DongleState.transport = t.name
                if (t.present()) dispatch(Event.DongleAttached)
            }
            Effect.OpenTransport -> openTransport()
            Effect.RequestPermission -> requestPermission()
            Effect.SendInit -> sendInit()
            Effect.CloseTransport -> closeTransport()
            is Effect.Timer -> h.postDelayed({ dispatch(Event.Timeout(fx.token)) }, fx.delayMs)
            is Effect.StateChanged -> onStateChanged(fx.state)
        }
    }

    private fun chooseTransport(): Transport = when (app.settings.transport) {
        "bridge" -> BridgeTransport(app.settings.bridgePort)
        "mock" -> MockTransport(this)
        else -> usbTransport
    }

    private fun openTransport() {
        val t = transport ?: chooseTransport().also { transport = it }
        Marks.resetSession()
        Marks.mark(Marks.M.DONGLE_FOUND)
        when (val r = t.open()) {
            is OpenResult.Ok -> {
                Marks.mark(Marks.M.PERMISSION)
                DongleState.usbInfo = r.link.description
                NativeLink.nativeResetStats()
                applyVideoSettings()
                applyAudioSettings()
                if (!NativeLink.loaded || !NativeLink.nativeStart(r.link.fd, r.link.epIn, r.link.epOut, r.link.kind, 2000)) {
                    t.close()
                    dispatch(Event.TransportFailed("native start failed"))
                    return
                }
                applySurface()
                Marks.mark(Marks.M.USB_OPEN)
                AppLog.i("link", "open: ${r.link.description}")
                dispatch(Event.TransportOpened)
            }
            OpenResult.NoDevice -> sm.noDongle().forEach { run(it) }
            OpenResult.NoPermission -> sm.needPermission().forEach { run(it) }
            is OpenResult.Failed -> {
                AppLog.w("link", "open failed: ${r.reason}")
                DongleState.lastError = r.reason
                dispatch(Event.TransportFailed(r.reason))
            }
        }
    }

    /**
     * If the user made NeoKit the default app for the dongle, Android grants the permission itself
     * when the dongle (re)appears, slightly after the attach broadcast. Wait briefly so no dialog
     * pops up after every dongle reset; ask only if it is still missing.
     */
    private fun requestPermission() {
        if (permissionPending) return
        permissionPending = true
        h.postDelayed({
            val dev = usbTransport.find()
            when {
                dev == null -> { permissionPending = false; dispatch(Event.DongleDetached) }
                usbTransport.hasPermission(dev) -> { permissionPending = false; dispatch(Event.PermissionGranted) }
                else -> { AppLog.i("link", "requesting USB permission"); usbTransport.requestPermission(dev) }
            }
        }, 1_500)
    }

    private fun closeTransport() {
        cancelConnectTimer()
        cancelPairTimer()
        cancelStallTimer()
        stopMic()
        NativeLink.nativeStop()
        for (i in sinks.indices) { sinks[i]?.stop(); sinks[i] = null }
        transport?.close()
        DongleState.clearSession()
    }

    fun sessionConfig(): SessionConfig {
        val s = app.settings
        val base = SessionConfig(
            nightMode = Night.isNight, rightHandDrive = s.rightHandDrive,
            wifi5g = s.wifi5g,
            micSource = if (s.micSource == "box") SessionConfig.MicSource.BOX else SessionConfig.MicSource.CAR,
            boxName = s.boxName,
        )
        return (s.currentProfile()?.toSession(base) ?: base).let { cfg ->
            // node-CarPlay (CarPlay) does not send android_work_mode; with Android Auto it is sent as 1
            if (s.phoneKind == "carplay") cfg.copy(androidWorkMode = null) else cfg
        }
    }

    /** iPhone mode: if no phone answers, let the dongle offer itself for Bluetooth pairing (node-CarPlay does so after 15 s). */
    private fun schedulePairing() {
        cancelPairTimer()
        val r = Runnable {
            pairTimer = null
            if (sm.state == State.WaitingForPhone) {
                AppLog.i("link", "no phone after 15 s: wifiPair (1012) - select AutoKit on the iPhone under Bluetooth")
                NativeLink.send(Outgoing.command(Cmd.WIFI_PAIR))
            }
        }
        pairTimer = r
        h.postDelayed(r, 15_000)
    }

    private fun cancelPairTimer() {
        pairTimer?.let { h.removeCallbacks(it) }
        pairTimer = null
    }

    private fun sendInit() {
        val cfg = sessionConfig()
        lastSession = cfg
        DongleState.requestedW = cfg.width
        DongleState.requestedH = cfg.height
        val msgs = InitSequence.build(cfg, System.currentTimeMillis())
        msgs.forEach { NativeLink.send(it) }
        Marks.mark(Marks.M.INIT_SENT)
        AppLog.i("link", "init sent: ${cfg.width}x${cfg.height}@${cfg.fps} dpi=${cfg.dpi} mic=${cfg.micSource} band=${if (cfg.wifi5g) "5GHz" else "2.4GHz"}")
        connectPolicy.onInit()
        scheduleConnect(connectPolicy.next())
        if (app.settings.phoneKind == "carplay") schedulePairing()
    }

    /** wifiConnect (1002) starts the dongle's phone search; repeat until a phone is plugged. */
    private fun scheduleConnect(delay: Long) {
        cancelConnectTimer()
        val r = Runnable {
            connectTimer = null
            val st = sm.state
            if (st == State.WaitingForPhone || st == State.Starting) {
                AppLog.i("link", "wifiConnect")
                NativeLink.send(Outgoing.command(Cmd.WIFI_CONNECT))
                scheduleConnect(connectPolicy.next())
            }
        }
        connectTimer = r
        h.postDelayed(r, delay)
    }

    private fun cancelConnectTimer() {
        connectTimer?.let { h.removeCallbacks(it) }
        connectTimer = null
    }

    // ---------------------------------------------------------------- "plugged, but no picture" (StallPolicy)
    private fun armStallWatch() {
        cancelStallTimer()
        val ms = if (debugStallMs > 0) debugStallMs else STALL_MS
        val r = Runnable {
            stallTimer = null
            if (sm.state is State.PhoneConnected) recover("no picture ${(ms + 500) / 1000} s after the phone plugged")
        }
        stallTimer = r
        h.postDelayed(r, ms)
    }

    private fun cancelStallTimer() {
        stallTimer?.let { h.removeCallbacks(it) }
        stallTimer = null
    }

    private fun videoArrived() {
        stallPolicy.onVideo()
        cancelStallTimer()
    }

    /** Stalled (StallPolicy): stay away from the dongle so it resets, then start over. The Wi-Fi band stays as set. */
    private fun recover(why: String) {
        if (!sm.isOpen()) return
        cancelStallTimer()
        val reason = "$why: dongle reset"
        AppLog.w("link", "stalled: $reason")
        DongleState.lastError = reason
        cancelConnectTimer()
        connectPolicy.onOwnReset(SystemClock.elapsedRealtime())
        dispatch(Event.ResetDongle(reason, DONGLE_RESET_HOLD_MS))
    }

    private fun onStateChanged(s: State) {
        DongleState.state = s
        DongleState.changed()
        AppLog.i("link", "state -> $s")
        updateNotification(stateText(s))
        if (s == State.WaitingForPhone && connectTimer == null) scheduleConnect(connectPolicy.next())
        if (s is State.PhoneConnected || s is State.Streaming) cancelConnectTimer()
        KeyRouter.onLinkState(s is State.Streaming || s is State.PhoneConnected)
    }

    /** Fresh language context, so a language switch also reaches the notification. */
    private fun lctx(): Context = Lang.wrap(applicationContext)

    fun stateText(s: State = sm.state): String = stateText(lctx(), s)

    /** After a language switch. */
    fun refreshNotification() = updateNotification(stateText())

    // ---------------------------------------------------------------- native callbacks (native threads)
    override fun onControl(type: Int, payload: ByteArray) {
        h.post { handleControl(type, payload) }
    }

    override fun onEvent(ev: Int, a: Long, b: Long, s: String?) {
        when (ev) {
            NativeLink.EV_FIRST_MESSAGE -> h.post { Marks.mark(Marks.M.FIRST_MESSAGE); dispatch(Event.DongleAlive) }
            NativeLink.EV_FIRST_VIDEO -> h.post { Marks.mark(Marks.M.FIRST_VIDEO); videoArrived(); dispatch(Event.VideoFrame) }
            // next phone session on the same link: the native side reports it only once per link
            NativeLink.EV_VIDEO_RESUMED -> h.post {
                if (sm.state is State.PhoneConnected) { videoArrived(); dispatch(Event.VideoFrame) }
            }
            NativeLink.EV_FIRST_FRAME_RENDERED -> { Marks.mark(Marks.M.FIRST_FRAME); AppLog.i("video", "first frame, decode latency ${b / 1000} ms") }
            NativeLink.EV_VIDEO_SIZE -> { DongleState.videoW = a.toInt(); DongleState.videoH = b.toInt(); DongleState.changed() }
            NativeLink.EV_DECODER_NAME -> { DongleState.decoderName = s ?: ""; DongleState.decoderLowLatency = a == 1L; DongleState.changed(); AppLog.i("video", "decoder $s lowLatency=${a == 1L}") }
            NativeLink.EV_DECODER_ERROR -> AppLog.w("video", "decoder error $s ($a)")
            NativeLink.EV_LINK_ERROR -> h.post {
                val gone = a == 19L || a == 108L || !(transport?.present() ?: false)  // ENODEV / ESHUTDOWN
                AppLog.w("link", "link error: $s (errno $a, dongle gone=$gone)")
                DongleState.lastError = s ?: "io"
                dispatch(Event.TransportFailed(s ?: "io", dongleGone = gone))
            }
            NativeLink.EV_AUDIO_SINK -> h.post { onAudioSink(a.toInt(), b, s ?: "") }
            NativeLink.EV_AUDIO_ROLE -> { DongleState.activeRoles[a.toInt()] = b == 1L; DongleState.changed() }
        }
    }

    private fun onAudioSink(role: Int, fmt: Long, kind: String) {
        DongleState.audioSinks[role] = if (kind == "closed") null else kind
        DongleState.changed()
        sinks[role]?.stop()
        sinks[role] = null
        if (kind == "java") {
            val rate = (fmt and 0xFFFFFFFFL).toInt()
            val ch = (fmt ushr 32).toInt()
            sinks[role] = AudioTrackSink(role, rate, ch).also { it.start() }
        }
        AppLog.i("audio", "role $role -> $kind")
    }

    private fun handleControl(type: Int, payload: ByteArray) {
        val m = DongleMessage.parse(type, payload)
        dispatch(Event.DongleAlive)
        if (type != MsgType.MEDIA_DATA) AppLog.i("dongle", m.describe())
        when (m) {
            is DongleMessage.Plugged -> {
                Marks.mark(Marks.M.PHONE_PLUGGED)
                cancelPairTimer()
                DongleState.phoneType = m.phoneType
                connectPolicy.reset()
                stallPolicy.onPlugged(SystemClock.elapsedRealtime())
                armStallWatch()
                dispatch(Event.Plugged(m.phoneType))
                h.post { GdModes.won(this, GdMode.WIN_LINK) }   // Automatik: the dongle phone wins
            }
            DongleMessage.Unplugged -> {
                connectPolicy.onUnplugged(SystemClock.elapsedRealtime())
                val noPicture = stallPolicy.onUnplugged(SystemClock.elapsedRealtime())
                stopMic()
                DongleState.clearSession()
                dispatch(Event.Unplugged)
                h.post { GdModes.lost(this, GdMode.WIN_LINK) }
                if (noPicture) recover("phone left without sending a picture")
                else scheduleConnect(connectPolicy.next())
            }
            is DongleMessage.Phase -> { DongleState.phase = m.value; DongleState.changed() }
            is DongleMessage.Command -> {
                DongleState.lastCommand = Cmd.name(m.code)
                DongleState.changed()
                when (m.code) {
                    Cmd.START_RECORD_AUDIO -> startMic()
                    Cmd.STOP_RECORD_AUDIO -> stopMic()
                    Cmd.DEVICE_NOT_FOUND, Cmd.CONNECT_DEVICE_FAILED -> if (sm.state == State.WaitingForPhone) {
                        when (val a = connectPolicy.onNotFound(SystemClock.elapsedRealtime())) {
                            is PhoneConnectPolicy.Action.Retry -> scheduleConnect(a.delayMs)
                            is PhoneConnectPolicy.Action.ResetDongle -> {
                                cancelConnectTimer()
                                dispatch(Event.ResetDongle("phone not found: dongle reset", a.holdMs))
                            }
                        }
                    }
                }
            }
            is DongleMessage.Audio -> when (m.command) {
                AudioCmd.SIRI_START, AudioCmd.PHONECALL_START -> startMic()
                AudioCmd.SIRI_STOP, AudioCmd.PHONECALL_STOP -> stopMic()
            }
            is DongleMessage.Text -> when (type) {
                MsgType.SOFTWARE_VERSION -> { DongleState.firmware = m.text; DongleState.changed() }
                MsgType.BT_DEVICE_NAME -> { DongleState.btName = m.text; DongleState.changed() }
                MsgType.WIFI_DEVICE_NAME -> { DongleState.wifiName = m.text; DongleState.changed() }
                MsgType.BOX_SETTINGS -> DongleState.applyBoxSettings(m.text)
            }
            is DongleMessage.MediaData -> m.json?.let { DongleState.applyMedia(it) }
            else -> {}
        }
    }

    // ---------------------------------------------------------------- microphone
    private fun startMic() {
        if (app.settings.micSource == "box") return  // dongle microphone: nothing to record here
        micWanted = true
        if (mic?.isRunning == true) return
        startAsForeground(withMic = true)
        val s = app.settings
        val m = MicCapture({ buf, n -> NativeLink.nativeSendMic(buf, n, 5) }, { lvl -> DongleState.micLevel = lvl; DongleState.changed() })
        if (m.start(MicCapture.Options(s.micAec, s.micNs, s.micAgc, s.micGain))) {
            mic = m
            DongleState.micActive = true
            DongleState.changed()
        } else {
            AppLog.w("mic", "could not start microphone")
        }
    }

    private fun stopMic() {
        micWanted = false
        mic?.stop()
        mic = null
        if (DongleState.micActive) { DongleState.micActive = false; DongleState.changed() }
    }

    // ---------------------------------------------------------------- surface
    /** Called by MainActivity (main thread). null = surface going away: switch to the placeholder NOW. */
    fun setUiSurface(s: Surface?) {
        uiSurface = s
        applySurface()
    }

    private fun applySurface() {
        val target = uiSurface ?: placeholderSurface()
        NativeLink.nativeSetSurface(target)
    }

    /** Hidden sink so the decoder keeps its state while no screen is visible (AA sends almost no key frames). */
    private fun placeholderSurface(): Surface? {
        if (placeholder == null) {
            try {
                val w = maxOf(DongleState.videoW, lastSession?.width ?: 1280)
                val hgt = maxOf(DongleState.videoH, lastSession?.height ?: 720)
                placeholder = ImageReader.newInstance(w, hgt, ImageFormat.PRIVATE, 3).apply {
                    setOnImageAvailableListener({ r -> r.acquireLatestImage()?.close() }, h)
                }
            } catch (e: Exception) {
                AppLog.w("video", "placeholder surface failed", e)
            }
        }
        return placeholder?.surface
    }

    // ---------------------------------------------------------------- outgoing (UI/keys)
    fun sendAsync(msg: ByteArray) {
        tx.post { NativeLink.send(msg) }
    }

    fun sendCommand(code: Int) = sendAsync(Outgoing.command(code))

    fun isStreaming() = sm.state is State.Streaming

    fun currentState(): State = sm.state

    fun applyAudioSettings() {
        val s = app.settings
        if (NativeLink.loaded) NativeLink.nativeSetAudio(s.gains(), s.duckLevel, s.followDongleVolume, s.audioPrebufferMs,
            s.forceAudioTrack || Build.VERSION.SDK_INT < 28)
    }

    fun applyVideoSettings() {
        val s = app.settings
        if (NativeLink.loaded) NativeLink.nativeConfigureVideo(s.decoderName.ifEmpty { null }, s.lowLatency)
    }

    /** Profile/transport changed: close and open a fresh session. */
    fun restartSession(reason: String) {
        h.post {
            AppLog.i("link", "restart session: $reason")
            permissionPending = false
            val cfg = sessionConfig()
            val old = lastSession
            val phoneUp = sm.state is State.PhoneConnected || sm.state is State.Streaming
            if (phoneUp && old != null && (old.width != cfg.width || old.height != cfg.height || old.dpi != cfg.dpi || old.fps != cfg.fps)) {
                // a new Open with another size drops the AA session and the dongle then cannot find
                // the phone until it was reset (docs/protokoll.md)
                connectPolicy.onOwnReset(SystemClock.elapsedRealtime())
                dispatch(Event.ResetDongle("new video settings: dongle reset", DONGLE_RESET_HOLD_MS))
                return@post
            }
            dispatch(Event.Stop)
            dispatch(Event.Start)
        }
    }

    private val nightListener: (Boolean) -> Unit = { night ->
        if (app.settings.syncNightToPhone && sm.isOpen()) {
            sendAsync(Outgoing.sendInt(DongleFile.NIGHT_MODE, if (night) 1 else 0))
            sendCommand(if (night) Cmd.NIGHT_ON else Cmd.NIGHT_OFF)
            AppLog.i("link", "night mode -> $night")
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> h.post {
                    if (usbTransport.present()) { AppLog.i("link", "usb attached"); dispatch(Event.DongleAttached) }
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> h.post {
                    if (transport is UsbTransport && !usbTransport.present()) { AppLog.i("link", "usb detached"); dispatch(Event.DongleDetached) }
                }
                UsbTransport.ACTION_PERMISSION -> h.post {
                    permissionPending = false
                    val ok = i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    AppLog.i("link", "usb permission granted=$ok")
                    dispatch(if (ok) Event.PermissionGranted else Event.PermissionDenied)
                }
                Intent.ACTION_SCREEN_ON -> h.post {
                    // radios often sleep instead of rebooting: re-check the dongle on wake
                    if (sm.state == State.NoDongle && (transport?.present() == true)) dispatch(Event.DongleAttached)
                }
            }
        }
    }
}
