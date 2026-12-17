package app.neokit.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.neokit.R
import app.neokit.core.AppLog
import app.neokit.core.DirectLink
import app.neokit.core.DeviceInfo
import app.neokit.core.GpsMeter
import app.neokit.core.Marks
import app.neokit.core.AppCatalog
import app.neokit.glassdrive.GdModes
import app.neokit.logic.GdMode
import app.neokit.glassdrive.GdService
import app.neokit.glassdrive.GlassDriveActivity
import app.neokit.logic.Pages
import app.neokit.link.DongleState
import app.neokit.link.LinkService
import app.neokit.protocol.Cmd
import app.neokit.protocol.DisplayAdvisor
import app.neokit.protocol.PhoneType
import app.neokit.protocol.LinkStateMachine.State
import app.neokit.protocol.Outgoing
import app.neokit.protocol.VideoFit

/**
 * Home screen: the projected Android Auto picture (SurfaceView, decoded natively) plus a light
 * glass status panel while no picture is streaming, and beside it the launcher pages of
 * [LauncherPages] (Sound, Apps, Speed). Touch on the picture goes straight to the dongle.
 */
class MainActivity : BaseActivity(), SurfaceHolder.Callback {
    private lateinit var root: FrameLayout
    private lateinit var videoFrame: FrameLayout
    private lateinit var surfaceView: SurfaceView
    private lateinit var overlay: FrameLayout
    private lateinit var handle: View
    private var stateText: TextView? = null
    private var detailText: TextView? = null
    private var menuOpen = false
    private var unobserve: (() -> Unit)? = null
    private var lastVideo = listOf(0, 0, 0, 0)
    private var fit: VideoFit? = null

    // ---------------------------------------------------------------- launcher pages
    private val pageViews = arrayOfNulls<View>(Pages.COUNT - 1)   // index 0 = Sound, 1 = Apps, 2 = Speed, 3 = Widgets; the picture is page 0
    private lateinit var dockSlot: FrameLayout
    private val main = Handler(Looper.getMainLooper())
    private var page = 0
    private val pages by lazy { LauncherPages(this, { showPage(it) }, { askGps() }) }
    private val ticker = object : Runnable {
        override fun run() { pages.tick(); DirectLink.onNoDongle(this@MainActivity, app.settings, DongleState.state == State.NoDongle); main.postDelayed(this, 1_000) }
    }

    /** Swipes between the pages; a horizontal drag takes over from sliders and lists, but never on the live picture. */
    private class SwipeFrame(ctx: android.content.Context, val canSwipe: () -> Boolean, val onSwipe: (next: Boolean) -> Unit) : FrameLayout(ctx) {
        private var downX = 0f
        private var downY = 0f
        private var armed = false
        private var swiping = false
        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { armed = canSwipe(); downX = ev.x; downY = ev.y; swiping = false }
                MotionEvent.ACTION_MOVE -> if (armed && !swiping) {
                    val dx = ev.x - downX
                    val dy = ev.y - downY
                    val t = resources.displayMetrics.density * 28
                    if (kotlin.math.abs(dx) > t && kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.5f) swiping = true
                }
            }
            return swiping
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (!swiping) return false
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                swiping = false
                val dx = ev.x - downX
                if (kotlin.math.abs(dx) > resources.displayMetrics.density * 56) onSwipe(dx < 0)
            }
            return true
        }
    }

    fun showPage(i: Int) {
        val i2 = i.coerceIn(0, Pages.COUNT - 1)
        // GlassDrive mode: page 0 is the phone's picture, which lives in its own activity
        if (i2 == 0 && GdModes.glassdrive(this)) { GdService.openPage(this); return }
        if (i2 == page) return
        val old = page
        LauncherStats.measureSwitch(this)
        page = i2
        pages.visiblePage = i2
        menuOpen = false
        val w = root.width
        val anim = w > 0
        val slide = anim && i2 != 0 && old != 0
        if (i2 != 0) {
            val v = pageView(i2)
            v.visibility = View.VISIBLE
            pages.setActive(v, true)
            if (anim) v.animate().withLayer()
            if (slide) { v.alpha = 0.4f; v.translationX = (if (i2 > old) w / 5 else -w / 5).toFloat(); v.animate().alpha(1f).translationX(0f).setDuration(260).start() }
            else if (anim) { v.alpha = 0f; v.scaleX = 0.96f; v.scaleY = 0.96f; v.translationX = 0f; v.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(260).start() }
            else { v.animate().cancel(); v.alpha = 1f; v.scaleX = 1f; v.scaleY = 1f; v.translationX = 0f }
        }
        if (old != 0) pageViews[old - 1]?.let { v ->
            pages.setActive(v, false)
            if (anim) v.animate().withLayer().alpha(0f).scaleX(0.97f).scaleY(0.97f).setDuration(200)
                .withEndAction { if (page != old) v.visibility = View.GONE; v.alpha = 1f; v.scaleX = 1f; v.scaleY = 1f }.start()
            else { v.animate().cancel(); v.alpha = 1f; v.scaleX = 1f; v.scaleY = 1f; v.visibility = View.GONE }
        }
        dockSlot.bringToFront()
        pages.selectDock(i2, anim)
        updateState()
    }

    private fun pageView(i: Int): View {
        pageViews[i - 1]?.let { return it }
        val v = when (i) { 1 -> pages.sound(); 2 -> pages.apps(); 3 -> pages.speedometer(); else -> pages.widgetPage() }
        pageViews[i - 1] = v
        root.addView(v, FrameLayout.LayoutParams(-1, -1))
        return v
    }

    /** One page again (favourites, hidden apps, new app list); the others stay. */
    fun rebuildPage(i: Int) {
        if (i !in 1 until Pages.COUNT) return
        val old = pageViews[i - 1] ?: return
        val idx = root.indexOfChild(old)
        root.removeView(old)
        pageViews[i - 1] = null
        val v = pageView(i)
        root.removeView(v); root.addView(v, idx, FrameLayout.LayoutParams(-1, -1))
        // keep the scroll position (favourite/colour changes would otherwise jump to the top)
        val y = findScroll(old)?.scrollY ?: 0
        if (y > 0) findScroll(v)?.let { sv -> sv.post { sv.scrollTo(0, y) } }
        v.visibility = if (page == i) View.VISIBLE else View.GONE
        pages.setActive(v, page == i)
        dockSlot.bringToFront()
    }

    private fun findScroll(v: View): android.widget.ScrollView? {
        if (v is android.widget.ScrollView) return v
        if (v is android.view.ViewGroup) for (k in 0 until v.childCount) findScroll(v.getChildAt(k))?.let { return it }
        return null
    }

    /** What the pages look like depends on these; rebuilt on return only when one changed. */
    private fun designKey(): String {
        val s = app.settings
        return listOf(Night.isNight, Glass.level(this), s.accent, s.wallpaperUri, s.moveBlobs, s.glassIcons, s.iconPack, s.iconWatercolor, s.language,
            s.gaugeDesign, s.dspPackage, s.hiddenApps, s.favouriteApps, EmbedProbe.summary(), GpsMeter.hasPermission(this), SystemWrite.granted(this)).joinToString()
    }
    private var builtKey = ""

    /** Day/night or language switch, changed favourites: build the pages again. */
    fun rebuildLauncher() {
        builtKey = designKey()
        for (i in pageViews.indices) { pageViews[i]?.let { root.removeView(it) }; pageViews[i] = null }
        pages.clear()
        rebuildDock()
        if (page != 0) { pageView(page).visibility = View.VISIBLE; dockSlot.bringToFront() }
    }

    private fun rebuildDock() {
        dockSlot.removeAllViews()
        dockSlot.addView(pages.dock().also { it.select(page, false) }, FrameLayout.LayoutParams(-1, -2))
        dockSlot.bringToFront()   // pages are added later and would cover the dock
    }

    private fun askGps() {
        requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 2)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1) SystemWrite.request(this)
        if (requestCode == 2 && GpsMeter.hasPermission(this)) { GpsMeter.start(this); rebuildLauncher() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ensureProfile()
        buildRoot()
        render()
        handleIntent(intent)
        // GlassDrive mode: this page is not the picture, the phone's stream is (GdModes owns that).
        if (GdModes.glassdrive(this)) {
            GdService.start(this)
            if (page == 0) GdService.openPage(this)   // not when the phone sent us to the launcher
        } else {
            LinkService.start(this, "activity")
            if (GdModes.receiver(this)) GdService.start(this)   // Automatik: GlassDrive waits too
        }
        askPermissions()
        appsObs = AppCatalog.observe { rebuildPage(Pages.APPS) }   // list loaded or app (un)installed
        root.postDelayed({ AppCatalog.warmUp() }, 300)
        root.post { if (LauncherStats.homeDrawnMs < 0) LauncherStats.homeDrawnMs = android.os.SystemClock.elapsedRealtime() - Marks.get(Marks.M.PROCESS_START) }
    }

    private var appsObs: (() -> Unit)? = null
    private var modeMark: ((String) -> Unit)? = null

    override fun onDestroy() { appsObs?.invoke(); super.onDestroy() }

    companion object {
        const val EXTRA_PAGE = "app.neokit.page"
        const val EXTRA_PAGE_STEP = "app.neokit.pagestep"
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        // back bar over the DSP app / page keys: exact page
        i?.getIntExtra(EXTRA_PAGE, -1)?.let { if (it >= 0) { i.removeExtra(EXTRA_PAGE); showPage(it) } }
        i?.getIntExtra(EXTRA_PAGE_STEP, 0)?.let { if (it != 0) { i.removeExtra(EXTRA_PAGE_STEP); showPage(Pages.step(page, it)) } }
        // test hook (debug builds only): adb shell am start ... --es transport mock|bridge|usb
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            i?.getStringExtra("transport")?.let { t ->
                if (t != app.settings.transport) { app.settings.transport = t; LinkService.instance?.restartSession("test hook transport=$t") }
            }
            i?.getStringExtra("touch")?.let { app.settings.touchMode = it }
            // test hook: adb shell am start ... --ei stallms 800 (short "plugged, but no picture" time)
            i?.getIntExtra("stallms", 0)?.let { if (it > 0) LinkService.debugStallMs = it.toLong() }
            // test hook: --ei page 0..3 opens a home screen page
            i?.getIntExtra("page", -1).let { if (it != null && it >= 0) { if (it >= 2) pageView(it).visibility = View.VISIBLE; showPage(it) } }
        }
        if (i?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            AppLog.i("ui", "started by USB attach (permission granted by the system)")
            // in GlassDrive mode a plugged phone is the stream cable, not the dongle
            if (GdModes.receiver(this)) GdService.instance?.usbAttached()
            if (GdModes.dongle(this)) LinkService.start(this, "attach")
        }
    }

    override fun onStart() {
        super.onStart()
        Marks.mark(Marks.M.ACTIVITY_VISIBLE)
        unobserve = DongleState.observe { updateState() }
        main.post(ticker)
        if (GpsMeter.hasPermission(this)) GpsMeter.start(this)
        BackBar.hide(this)
        // rebuilding all pages costs ~100 ms on the radio: only when a design setting changed
        if (::dockSlot.isInitialized && designKey() != builtKey) rebuildLauncher()
    }

    override fun onStop() {
        main.removeCallbacks(ticker)
        GpsMeter.stop()
        unobserve?.invoke()
        unobserve = null
        super.onStop()
    }

    private fun askPermissions() {
        val need = ArrayList<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) need += Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) need += Manifest.permission.POST_NOTIFICATIONS
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1)
        else SystemWrite.request(this)   // after the runtime permissions, not on top of them
    }

    /** First start: measure the display and store the suggested profile (the "Erkennen" logic). */
    private fun ensureProfile() {
        val s = app.settings
        if (s.profiles().isNotEmpty()) return
        val facts = DeviceInfo.displayFacts(this, s.immersive)
        val sug = DisplayAdvisor.suggest(facts)
        s.saveProfiles(listOf(sug.best))
        s.activeProfile = sug.best.id
        AppLog.i("ui", "first start: profile ${sug.best} from $facts; notes=${sug.notes}")
    }

    private fun buildRoot() {
        // swipes only where no live picture takes the touch
        root = SwipeFrame(this, { page != 0 || menuOpen || DongleState.state !is State.Streaming }) { next ->
            showPage((page + if (next) 1 else -1).coerceIn(0, Pages.COUNT - 1))
        }.apply { setBackgroundColor(0xFF000000.toInt()) }
        videoFrame = FrameLayout(this)
        surfaceView = SurfaceView(this)
        surfaceView.holder.addCallback(this)
        surfaceView.setOnTouchListener { _, ev -> onVideoTouch(ev); true }
        videoFrame.addView(surfaceView, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        root.addView(videoFrame, FrameLayout.LayoutParams(-1, -1))
        overlay = FrameLayout(this)
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        // Edge zone over the live picture: tap opens the menu, a vertical or sideways drag that starts
        // here changes the page. Touches outside it go to Android Auto unchanged.
        handle = View(this).apply {
            setOnClickListener { menuOpen = true; updateState() }
            var downX = 0f; var downY = 0f; var fired = false
            setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; fired = false }
                    MotionEvent.ACTION_MOVE -> if (!fired) {
                        val dx = e.rawX - downX; val dy = e.rawY - downY
                        if (dx > ui.dp(48) || kotlin.math.abs(dy) > ui.dp(48)) {
                            fired = true
                            showPage(if (dx > 0 || dy < 0) Pages.step(page, 1) else Pages.step(page, -1))
                        }
                    }
                    MotionEvent.ACTION_UP -> if (!fired) v.performClick()
                }
                true
            }
        }
        root.addView(handle, FrameLayout.LayoutParams(ui.dp(28), ui.dp(96), Gravity.START or Gravity.CENTER_VERTICAL))
        dockSlot = FrameLayout(this).apply { setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(10)) }
        root.addView(dockSlot, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        setContentView(root)
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layoutVideo() }
    }

    override fun render() {
        if (!::overlay.isInitialized) return
        overlay.removeAllViews()
        overlay.background = Glass.background(ui.level)
        if (::dockSlot.isInitialized) rebuildLauncher()
        if (ui.level != Glass.Level.OFF) {
            val deco = FrameLayout(this)
            deco.addView(View(this).apply { background = Glass.blob(ui.p.blobA) },
                FrameLayout.LayoutParams(ui.dp(520), ui.dp(520)).apply { leftMargin = -ui.dp(100); topMargin = -ui.dp(140) })
            deco.addView(View(this).apply { background = Glass.blob(ui.p.blobB) },
                FrameLayout.LayoutParams(ui.dp(560), ui.dp(560), Gravity.END or Gravity.BOTTOM).apply { rightMargin = -ui.dp(120); bottomMargin = -ui.dp(180) })
            Glass.applyBlur(deco, ui.level)
            overlay.addView(deco, FrameLayout.LayoutParams(-1, -1))
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Glass.panel(ui.level, ui.dpf(28))
            setPadding(ui.dp(28), ui.dp(22), ui.dp(28), ui.dp(22))
        }
        col.addView(ui.text(getString(R.string.app_name), 15f, bold = true, dim = true))
        stateText = ui.text("", 28f, bold = true)
        col.addView(stateText)
        detailText = ui.text("", 16f, dim = true)
        col.addView(detailText, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ui.dp(10) })
        // the picture switch right where one waits for the phone
        modeMark = ui.segmented(col, modeOptions(), GdMode.shown(app.settings.gdMode, app.settings.phoneKind)) { m ->
            AppLog.i("ui", "mode: ${GdModes.apply(this, m)}")
            if (GdModes.receiver(this)) GdService.start(this)
            if (GdModes.dongle(this)) LinkService.start(this, "mode switch")
        }
        ui.buttonRow(col, getString(R.string.btn_settings) to { open(SettingsActivity::class.java) },
            getString(R.string.btn_profiles) to { open(ProfilesActivity::class.java) })
        ui.buttonRow(col, getString(R.string.btn_diagnose) to { open(DiagnoseActivity::class.java) },
            getString(R.string.btn_info) to { open(InfoActivity::class.java) })
        fun go(i: Int) { menuOpen = false; showPage(i) }
        if (DongleState.phoneType == PhoneType.CARPLAY)
            ui.buttonRow(col, getString(R.string.btn_siri) to { LinkService.instance?.sendCommand(Cmd.SIRI); menuOpen = false; updateState() })
        ui.buttonRow(col, getString(R.string.page_sound) to { go(1) }, getString(R.string.btn_apps) to { go(2) }, getString(R.string.page_dash) to { go(3) })
        val back = ui.pill(getString(R.string.btn_back_to_picture), accent = true) { menuOpen = false; updateState() }
        back.tag = "back"
        col.addView(back, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(8) })
        val direct = ui.pill(tr("Direkt verbinden (ZLink)", "Connect directly (ZLink)"), accent = true) {
            DirectLink.find(this, app.settings)?.let { DirectLink.open(this, it) }
        }
        direct.tag = "zlink"
        col.addView(direct, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(8) })
        val retry = ui.pill(getString(R.string.btn_usb_permission)) { LinkService.instance?.restartSession("permission retry") }
        retry.tag = "retry"
        col.addView(retry, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(8) })
        val w = minOf(resources.displayMetrics.widthPixels - ui.dp(48), ui.dp(560))
        overlay.addView(col, FrameLayout.LayoutParams(w, -2, Gravity.CENTER))
        handle.background = Glass.overlayPanel(ui.dpf(14))
        handle.alpha = 0.35f
        updateState()
    }

    private fun open(c: Class<*>) = startActivity(Intent(this, c))

    private fun updateState() {
        modeMark?.invoke(GdMode.shown(app.settings.gdMode, app.settings.phoneKind))
        val st = DongleState.state
        val streaming = st is State.Streaming
        val onAuto = page == 0
        overlay.visibility = if (onAuto && (!streaming || menuOpen)) View.VISIBLE else View.GONE
        handle.visibility = if (onAuto && streaming && !menuOpen) View.VISIBLE else View.GONE
        // over the live picture nothing but the handle (left edge) covers Android Auto
        dockSlot.visibility = if (onAuto && streaming && !menuOpen) View.GONE else View.VISIBLE
        // over live video the panel background must not hide the picture completely
        overlay.background?.alpha = if (streaming) 140 else 255
        stateText?.text = LinkService.stateText(this, st)
        val d = StringBuilder()
        // steps until the picture: never an empty area on the AA page
        if (!streaming) {
            val step = when (st) { State.Opening, State.Starting -> 1; State.WaitingForPhone -> 2; is State.PhoneConnected -> 3; else -> 0 }
            if (step > 0) d.append(getString(R.string.aa_steps, if (step > 1) "✓" else "…", if (step > 2) "✓" else if (step == 2) "…" else "–",
                if (step == 3) "…" else "–")).append('\n')
        }
        if (DongleState.linkType.isNotEmpty()) d.append(getString(R.string.detail_link, DongleState.linkType)).append('\n')
        if (DongleState.phoneName.isNotEmpty()) d.append(getString(R.string.detail_phone, DongleState.phoneName, DongleState.phoneModel)).append('\n')
        if (DongleState.firmware.isNotEmpty()) d.append(getString(R.string.detail_dongle, DongleState.btName, DongleState.firmware)).append('\n')
        if (DongleState.transport != "usb") d.append(getString(R.string.detail_transport, DongleState.transport)).append('\n')
        if (DongleState.lastError.isNotEmpty() && st is State.Backoff) d.append(DongleState.lastError)
        detailText?.text = d.toString().trim()
        overlay.findViewWithTag<View>("back")?.visibility = if (streaming) View.VISIBLE else View.GONE
        val zl = if (st == State.NoDongle && app.settings.zlinkMode != "off") DirectLink.find(this, app.settings) else null
        overlay.findViewWithTag<TextView>("zlink")?.let { it.visibility = if (zl != null) View.VISIBLE else View.GONE; if (zl != null) it.text = tr("Direkt verbinden (${zl.label})", "Connect directly (${zl.label})") }
        overlay.findViewWithTag<View>("retry")?.visibility = if (st == State.NeedPermission) View.VISIBLE else View.GONE
        keepScreenOn(streaming && app.settings.keepScreenOn)
        val v = listOf(DongleState.videoW, DongleState.videoH, DongleState.requestedW, DongleState.requestedH)
        if (v != lastVideo) { lastVideo = v; layoutVideo() }
    }

    /**
     * The AA page must get the whole display profile: if system bars shrink the window, the picture
     * would be scaled down and the reported area would be wrong. Shown in the diagnose screen.
     */
    private fun checkArea(reqW: Int, reqH: Int, aw: Int, ah: Int, f: VideoFit) {
        val real = android.util.DisplayMetrics()
        @Suppress("DEPRECATION") windowManager.defaultDisplay.getRealMetrics(real)
        val full = root.width >= real.widthPixels && root.height >= real.heightPixels
        val scaled = f.surfaceW < reqW || f.surfaceH < reqH
        LauncherStats.areaOk = full && !scaled
        LauncherStats.areaText = "Profil ${reqW}x$reqH, Fenster ${root.width}x${root.height} von ${real.widthPixels}x${real.heightPixels}, " +
            "Fläche ${aw}x$ah, Bild ${f.surfaceW}x${f.surfaceH}" +
            (if (!full) " – Systemleisten verkleinern das Fenster" else "") + (if (scaled) " – Bild verkleinert" else "")
    }

    /** Fit the video (aspect kept) into the screen minus the profile's safe-area margins. */
    private fun layoutVideo() {
        val prof = app.settings.currentProfile()
        val reqW = if (DongleState.requestedW > 0) DongleState.requestedW else prof?.width ?: 1280
        val reqH = if (DongleState.requestedH > 0) DongleState.requestedH else prof?.height ?: 720
        val vw = if (DongleState.videoW > 0) DongleState.videoW else reqW
        val vh = if (DongleState.videoH > 0) DongleState.videoH else reqH
        val ml = prof?.marginLeft ?: 0; val mt = prof?.marginTop ?: 0
        val mr = prof?.marginRight ?: 0; val mb = prof?.marginBottom ?: 0
        val aw = root.width - ml - mr
        val ah = root.height - mt - mb
        if (aw <= 0 || ah <= 0) return
        val f = VideoFit.compute(vw, vh, reqW, reqH, aw, ah)
        fit = f
        checkArea(reqW, reqH, aw, ah, f)
        val lp = surfaceView.layoutParams as FrameLayout.LayoutParams
        if (lp.width == f.surfaceW && lp.height == f.surfaceH && videoFrame.paddingLeft == ml && videoFrame.paddingTop == mt) return
        videoFrame.setPadding(ml, mt, mr, mb)
        // the frame may be larger than the area: its black border lies outside and is clipped
        lp.width = f.surfaceW
        lp.height = f.surfaceH
        lp.gravity = Gravity.CENTER
        surfaceView.layoutParams = lp
    }

    // ---------------------------------------------------------------- surface
    override fun surfaceCreated(holder: SurfaceHolder) {
        LinkService.pendingSurface = holder.surface
        LinkService.instance?.setUiSurface(holder.surface)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        // must stop rendering into this surface before returning
        LinkService.pendingSurface = null
        LinkService.instance?.setUiSurface(null)
    }

    // ---------------------------------------------------------------- touch
    private fun onVideoTouch(ev: MotionEvent) {
        val svc = LinkService.instance ?: return
        if (DongleState.state !is State.Streaming) return
        val f = fit ?: return
        if (AppLog.verbose && ev.actionMasked == MotionEvent.ACTION_DOWN) AppLog.i("touch", "down %.0f,%.0f -> %.3f,%.3f (surface %dx%d, %s)".format(ev.x, ev.y, f.normX(ev.x), f.normY(ev.y), f.surfaceW, f.surfaceH, app.settings.touchMode))
        if (app.settings.touchMode == "multi") {
            val n = ev.pointerCount
            val xs = FloatArray(n) { f.normX(ev.getX(it)) }
            val ys = FloatArray(n) { f.normY(ev.getY(it)) }
            val ids = IntArray(n) { ev.getPointerId(it) }
            val changed = ev.actionIndex
            val acts = IntArray(n) { Outgoing.MultiAction.MOVE }
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> acts[changed] = Outgoing.MultiAction.DOWN
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> acts[changed] = Outgoing.MultiAction.UP
            }
            svc.sendAsync(Outgoing.multiTouch(xs, ys, acts, ids))
        } else {
            val action = when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> Outgoing.TouchAction.DOWN
                MotionEvent.ACTION_MOVE -> Outgoing.TouchAction.MOVE
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> Outgoing.TouchAction.UP
                else -> return
            }
            svc.sendAsync(Outgoing.touch(action, f.normX(ev.getX(0)), f.normY(ev.getY(0))))
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            when {
                menuOpen -> { menuOpen = false; updateState() }
                page != 0 -> showPage(0)
                DongleState.state is State.Streaming -> { menuOpen = true; updateState() }
                app.settings.launcherMode -> {}
                else -> moveTaskToBack(true)
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}
