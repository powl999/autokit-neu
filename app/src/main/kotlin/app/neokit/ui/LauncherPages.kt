package app.neokit.ui

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.view.View.MeasureSpec
import app.neokit.glassdrive.GdModes
import app.neokit.NeoKitApp
import app.neokit.R
import app.neokit.core.AppCatalog
import app.neokit.core.Watercolor
import app.neokit.logic.AppLists
import app.neokit.core.GpsMeter
import app.neokit.link.DongleState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The home screen pages beside the Android Auto picture: Sound (volume, the radio's DSP app, music),
 * Apps, Speed (GPS). Each page is a full view; [MainActivity] pages between them and shows [dock].
 * Built with the plain views of [UiBuilder]; live values are refreshed by [tick] while visible.
 */
class LauncherPages(private val act: BaseActivity, private val onPage: (Int) -> Unit, private val askGps: () -> Unit) {
    private val ui get() = act.ui
    private val settings get() = (act.application as NeoKitApp).settings
    private val p get() = ui.p
    private val clockViews = ArrayList<TextView>()
    private val dateViews = ArrayList<TextView>()
    private val speedViews = ArrayList<Pair<LinearLayout, TextView>>()
    private val nightButtons = ArrayList<IconView>()
    private val volumeBars = ArrayList<VolumeBar>()
    private val mediaViews = ArrayList<TextView>()
    private val gauges = ArrayList<GaugeView>()
    private val embedded = ArrayList<AppWindowView>()
    private val backdrops = ArrayList<Backdrop>()
    private var dashRows: Array<TextView> = emptyArray()
    private var dashStatus: TextView? = null
    private var dock: Dock? = null
    private var widgets: WidgetPage? = null

    fun widgetPage(): View = shell(Hue.apps) { col -> widgets = WidgetPage(this, act).also { it.build(col) } }

    /** Forget live views (before the pages are rebuilt). */
    fun clear() {
        clockViews.clear(); dateViews.clear(); speedViews.clear(); nightButtons.clear(); volumeBars.clear()
        embedded.forEach { it.release() }; embedded.clear()
        widgets?.release(); widgets = null; drive.clear()
        mediaViews.clear(); gauges.clear(); backdrops.clear(); dashRows = emptyArray(); dashStatus = null; dock = null
    }

    /** The drifting background runs only while its page is on screen. */
    fun setActive(page: View?, active: Boolean) {
        if (page is Backdrop) page.setActive(active)
    }

    /** Once a second while the home screen is visible. */
    fun tick() {
        val now = Date()
        val clock = SimpleDateFormat("HH:mm", Locale.getDefault()).format(now)
        val date = SimpleDateFormat("EEE d. MMM", Locale.getDefault()).format(now)
        clockViews.forEach { it.text = clock }
        dateViews.forEach { it.text = date }
        val speed = GpsMeter.speedKmh
        speedViews.forEach { (pill, t) ->
            pill.visibility = if (speed >= 0) View.VISIBLE else View.GONE
            if (speed >= 0) t.text = "${speed.toInt()} ${act.getString(R.string.unit_kmh)}"
        }
        // sun when it is dark (tap for light), moon when it is light
        val isNight = Night.isNight
        nightButtons.forEach { it.icon = if (isNight) IconView.SUN else IconView.MOON }
        volumeBars.forEach { it.sync() }
        val title = DongleState.mediaTitle
        mediaViews.forEach {
            it.text = if (title.isEmpty()) act.getString(R.string.music_none)
            else listOf(DongleState.mediaTitle, DongleState.mediaArtist).filter { s -> s.isNotEmpty() }.joinToString("\n")
        }
        val obdSpeed = app.neokit.core.ObdManager.values[app.neokit.obd.Pid.SPEED]?.takeIf { app.neokit.core.ObdManager.connected }
        val rpm = app.neokit.core.ObdManager.values[app.neokit.obd.Pid.RPM]?.takeIf { app.neokit.core.ObdManager.connected } ?: -1f
        gauges.forEach { it.setSpeed(obdSpeed ?: speed, Hue.dash, rpm) }
        if (visiblePage == app.neokit.logic.Pages.DASH || visiblePage == app.neokit.logic.Pages.WIDGETS) app.neokit.core.ObdManager.onScreen()
        if (visiblePage == app.neokit.logic.Pages.DASH) { refreshDash(); drive.tick() }
        if (visiblePage == app.neokit.logic.Pages.WIDGETS) widgets?.tick()
        dashStatus?.text = when {
            speed >= 0 -> ""
            GpsMeter.lastFixAgeMs < 0 -> act.getString(R.string.gps_search)
            else -> act.getString(R.string.gps_no_fix) + " · " + act.getString(R.string.gps_last_fix, GpsMeter.lastFixAgeMs / 1000)
        }
    }

    // ---------------------------------------------------------------- building blocks
    internal fun tint(c: Int, alpha: Int) = (c and 0x00FFFFFF) or (alpha shl 24)

    internal fun rounded(colors: IntArray, radiusDp: Float): GradientDrawable = GradientDrawable().apply {
        if (colors.size > 1) {
            gradientType = GradientDrawable.LINEAR_GRADIENT
            orientation = GradientDrawable.Orientation.TL_BR
            setColors(colors)
        } else setColor(colors[0])
        cornerRadius = ui.dpf(radiusDp.toInt())
    }

    /** Coloured square with a symbol. */
    internal fun iconChip(icon: Int, color: Int, sizeDp: Int = 22): View = FrameLayout(act).apply {
        background = rounded(intArrayOf(tint(color, if (Night.isNight) 0x59 else 0x40)), 12f)
        addView(IconView(act, icon, color, sizeDp), FrameLayout.LayoutParams(ui.dp(sizeDp + 12), ui.dp(sizeDp + 12), Gravity.CENTER))
    }

    /** Section title with a coloured symbol. */
    internal fun heading(parent: LinearLayout, icon: Int, color: Int, title: String) {
        val head = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(iconChip(icon, color))
        head.addView(ui.text(title, 17f, bold = true), LinearLayout.LayoutParams(-2, -2).apply { leftMargin = ui.dp(10) })
        parent.addView(head, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ui.dp(6) })
    }

    /** Glass card. [lp] lets cards sit side by side. */
    internal fun card(parent: LinearLayout, lp: LinearLayout.LayoutParams): LinearLayout {
        val c = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = Glass.panel(ui.level, ui.dpf(22))
            setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14))
            if (ui.level == Glass.Level.FULL) elevation = ui.dpf(2)
        }
        parent.addView(c, lp)
        return c
    }

    internal fun side(parent: LinearLayout): LinearLayout = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL
        parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(12) })
    }

    /** Round button with a symbol on a glass or coloured disc. */
    internal fun disc(icon: Int, color: Int, sizeDp: Int, fill: Int, onClick: () -> Unit): View = FrameLayout(act).apply {
        background = rounded(intArrayOf(if (fill == 0) p.panelTop else fill), 60f)
        if (fill == 0 && ui.level != Glass.Level.OFF) (background as GradientDrawable).setStroke(2, p.stroke)
        val ic = IconView(act, icon, color, sizeDp / 2)
        addView(ic, FrameLayout.LayoutParams(ui.dp(sizeDp), ui.dp(sizeDp), Gravity.CENTER))
        layoutParams = LinearLayout.LayoutParams(ui.dp(sizeDp), ui.dp(sizeDp))
        isClickable = true; isFocusable = true
        setOnClickListener { onClick() }
    }

    /** Two-line button in a colour gradient. */
    internal fun banner(colors: IntArray, icon: Int, title: String, subtitle: String, onClick: () -> Unit): LinearLayout =
        LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            background = rounded(colors, 20f)
            setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10))
            minimumHeight = ui.dp(92)
            isClickable = true; isFocusable = true
            setOnClickListener { onClick() }
            val top = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            top.addView(IconView(act, icon, Color.WHITE, 28))
            top.addView(ui.text(title, 18f, bold = true).apply { setTextColor(Color.WHITE) }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = ui.dp(8) })
            addView(top)
            if (subtitle.isNotEmpty()) addView(ui.text(subtitle, 13f).apply {
                setTextColor(Color.WHITE); gravity = Gravity.CENTER; maxLines = 2
            }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = ui.dp(2) })
        }

    private fun toggleNight() { Night.toggleManual() }

    /** Full page: backdrop, top bar (clock, speed, day/night), scrollable content. */
    internal fun shell(colors: IntArray, build: (LinearLayout) -> Unit): Backdrop {
        val frame = Backdrop(act, ui.level, colors, settings.moveBlobs, Wallpaper.get(act))
        backdrops += frame
        val outer = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        frame.addView(outer, FrameLayout.LayoutParams(-1, -1))
        val bar = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(ui.dp(22), ui.dp(8), ui.dp(18), 0)
        }
        val left = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        val clock = ui.text("", 36f, bold = true)
        left.addView(clock)
        clockViews += clock
        val date = ui.text("", 14f, bold = true, dim = true)
        left.addView(date)
        dateViews += date
        bar.addView(left)
        bar.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f))
        val pill = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            background = rounded(intArrayOf(Hue.ORANGE, Hue.CORAL), 20f)
            setPadding(ui.dp(14), ui.dp(5), ui.dp(16), ui.dp(5))
            visibility = View.GONE
        }
        pill.addView(IconView(act, IconView.GAUGE, Color.WHITE, 22))
        val speedText = ui.text("", 19f, bold = true).apply { setTextColor(Color.WHITE); setPadding(ui.dp(6), 0, 0, 0) }
        pill.addView(speedText)
        speedViews += pill to speedText
        bar.addView(pill, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = ui.dp(12) })
        val nightB = disc(IconView.MOON, Hue.VIOLET, 46, 0) { toggleNight() }
        bar.addView(nightB)
        nightButtons += (nightB as android.view.ViewGroup).getChildAt(0) as IconView
        outer.addView(bar)
        val scroll = ScrollView(act).apply { isVerticalScrollBarEnabled = false }
        val col = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(20), ui.dp(12), ui.dp(20), ui.dp(100))  // 100: room for the dock
        }
        scroll.addView(col)
        outer.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        build(col)
        return frame
    }

    /** Bottom bar with the four pages and a settings button; the coloured spot slides between them. */
    inner class Dock : FrameLayout(act) {
        private val spot: View
        private val tabs: LinearLayout
        private val icons = ArrayList<IconView>()
        private val labels = ArrayList<TextView>()

        init {
            background = Glass.panel(ui.level, ui.dpf(28))
            setPadding(ui.dp(5), ui.dp(5), ui.dp(5), ui.dp(5))
            clipToOutline = ui.level != Glass.Level.OFF
            spot = View(act).apply { background = rounded(intArrayOf(p.accent), 23f) }
            addView(spot, LayoutParams(0, LayoutParams.MATCH_PARENT))
            tabs = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
            addView(tabs, LayoutParams(-1, -2))
            val defs = listOf(Triple(IconView.CAR, R.string.page_auto, 0), Triple(IconView.NOTE, R.string.page_sound, 1),
                Triple(IconView.GRID, R.string.btn_apps, 2), Triple(IconView.GAUGE, R.string.page_dash, 3),
                Triple(IconView.STAR, R.string.page_widgets, 4))
            defs.forEach { (icon, title, i) ->
                val t = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
                val ic = IconView(act, icon, p.text, 24)
                t.addView(ic)
                // GlassDrive mode: the first tab is the phone's picture, named after it
                val name = if (i == 0 && GdModes.glassdrive(act)) "GlassDrive" else act.getString(title)
                val lb = ui.text(name, 12f, bold = true).apply { gravity = Gravity.CENTER }
                t.addView(lb)
                t.minimumHeight = ui.dp(58)
                t.setOnClickListener { onPage(i) }
                tabs.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
                icons += ic; labels += lb
            }
            val gear = disc(IconView.GEAR, p.text, 48, 0) { act.startActivity(Intent(act, SettingsActivity::class.java)) }
            // own cell: the round button keeps its size and sits in the middle of the bar (before it was
            // stretched to the cell width and stuck to the top edge)
            val gearCell = FrameLayout(act).apply { addView(gear, FrameLayout.LayoutParams(ui.dp(48), ui.dp(48), Gravity.CENTER)) }
            tabs.addView(gearCell, LinearLayout.LayoutParams(0, ui.dp(58), 0.62f).apply { leftMargin = ui.dp(4) })
        }

        /** Only the tabs set the height; the spot behind them gets exactly that height. */
        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val w = MeasureSpec.getSize(widthSpec)
            val innerW = MeasureSpec.makeMeasureSpec(w - paddingLeft - paddingRight, MeasureSpec.EXACTLY)
            tabs.measure(innerW, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            val h = tabs.measuredHeight + paddingTop + paddingBottom
            setMeasuredDimension(w, h)
            val innerH = h - paddingTop - paddingBottom
            tabs.measure(innerW, MeasureSpec.makeMeasureSpec(innerH, MeasureSpec.EXACTLY))
            spot.measure(MeasureSpec.makeMeasureSpec(spot.layoutParams.width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(innerH, MeasureSpec.EXACTLY))
        }

        override fun onLayout(ch: Boolean, l: Int, t: Int, r: Int, b: Int) {
            tabs.layout(paddingLeft, paddingTop, r - paddingRight, b - paddingBottom)
            spot.layout(0, paddingTop, spot.measuredWidth, b - paddingBottom)
        }

        fun select(i: Int, animate: Boolean) {
            for (k in icons.indices) {
                val on = k == i
                icons[k].setColor(if (on) p.accentText else p.text)
                labels[k].setTextColor(if (on) p.accentText else p.text)
            }
            fun place() {
                val t = tabs.getChildAt(i) ?: return
                if (t.width == 0) { tabs.post { place() }; return }
                spot.layoutParams = (spot.layoutParams as LayoutParams).apply { width = t.width - ui.dp(4) }
                val x = (t.left + ui.dp(2)).toFloat()
                if (animate && spot.width > 0) spot.animate().x(x).setDuration(240).start()
                else { spot.animate().cancel(); spot.x = x }
            }
            tabs.post { place() }
        }
    }

    fun dock(): Dock = Dock().also { dock = it }

    fun selectDock(i: Int, animate: Boolean) { dock?.select(i, animate) }

    // ---------------------------------------------------------------- Sound
    /** Volume change; without "modify system settings" some radios refuse it: then ask for it. */
    private fun setVolume(am: AudioManager, v: Int) {
        try { am.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0) }
        catch (e: SecurityException) { app.neokit.core.AppLog.w("launcher", "volume refused", e); SystemWrite.request(act) }
        if (!SystemWrite.granted(act)) SystemWrite.request(act)
    }

    private class VolumeBar(val bar: SeekBar, val label: TextView, val am: AudioManager) {
        var dragging = false
        fun sync() {
            if (dragging) return
            val v = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            if (bar.progress != v) bar.progress = v
            label.text = v.toString()
        }
    }

    fun sound(): View = shell(Hue.sound) { col ->
        val am = act.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val top = side(col).apply { layoutParams = (layoutParams as LinearLayout.LayoutParams).apply { topMargin = 0 } }

        val vol = card(top, LinearLayout.LayoutParams(0, -1, 1f))
        heading(vol, IconView.SPEAKER, Hue.BLUE, act.getString(R.string.sec_volume))
        val label = ui.text("", 40f, bold = true).apply { gravity = Gravity.END }
        vol.addView(label, LinearLayout.LayoutParams(-1, -2))
        val vb = VolumeBar(SeekBar(act).apply { max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC); minimumHeight = ui.dp(40) }, label, am)
        vb.bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, pr: Int, fromUser: Boolean) { label.text = pr.toString(); if (fromUser) setVolume(am, pr) }
            override fun onStartTrackingTouch(s: SeekBar) { vb.dragging = true }
            override fun onStopTrackingTouch(s: SeekBar) { vb.dragging = false }
        })
        vol.addView(vb.bar, LinearLayout.LayoutParams(-1, ui.dp(40)))
        if (!SystemWrite.granted(act)) vol.addView(ui.text(act.getString(R.string.write_settings_hint), 13f, dim = true).apply {
            setOnClickListener { SystemWrite.request(act) }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(6) })
        volumeBars += vb
        vb.sync()

        // The radio's DSP app: EQ, balance, ASP. Its settings sit in the car's MCU, so it is opened, not embedded.
        val dsp = card(top, LinearLayout.LayoutParams(0, -1, 1.2f).apply { leftMargin = ui.dp(12) })
        heading(dsp, IconView.SLIDERS, Hue.VIOLET, "DSP")
        val app = AppCatalog.dsp(act, settings.dspPackage)
        val open = banner(intArrayOf(Hue.VIOLET, Hue.PINK), IconView.SLIDERS, act.getString(R.string.dsp_open), app?.label ?: "") { openDsp() }
        open.setOnLongClickListener { chooseDsp(open); true }
        if (app != null && EmbedProbe.stage(app.pkg) == EmbedProbe.Stage.VIRTUAL_DISPLAY) {
            // stage 1: the DSP app itself as a window in the page
            dsp.addView(AppWindowView(act, app).also { embedded += it }, LinearLayout.LayoutParams(-1, ui.dp(320)))
        } else dsp.addView(open, LinearLayout.LayoutParams(-1, -1))
        val stageText = if (app == null) act.getString(R.string.dsp_none) else act.getString(R.string.dsp_hint) + "\n" +
            act.getString(R.string.embed_stage, EmbedProbe.summary())
        dsp.addView(ui.text(stageText, 13f, dim = true),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(6) })

        val music = card(col, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(12) })
        heading(music, IconView.NOTE, Hue.PINK, act.getString(R.string.sec_music))
        val track = ui.text(act.getString(R.string.music_none), 20f, bold = true).apply { maxLines = 2 }
        music.addView(track, LinearLayout.LayoutParams(-1, -2))
        mediaViews += track
        fun key(code: Int) {
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        }
        val buttons = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        buttons.addView(disc(IconView.PREV, p.text, 60, 0) { key(KeyEvent.KEYCODE_MEDIA_PREVIOUS) })
        buttons.addView(disc(IconView.PLAY, p.accentText, 74, p.accent) { key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) }
            .also { it.layoutParams = LinearLayout.LayoutParams(ui.dp(74), ui.dp(74)).apply { leftMargin = ui.dp(14); rightMargin = ui.dp(14) } })
        buttons.addView(disc(IconView.NEXT, p.text, 60, 0) { key(KeyEvent.KEYCODE_MEDIA_NEXT) })
        music.addView(buttons, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(8) })

        ui.buttonRow(col, act.getString(R.string.sec_neokit_sound) to { act.startActivity(Intent(act, SettingsActivity::class.java)) },
            act.getString(R.string.btn_system_settings) to { act.startActivity(Intent(Settings.ACTION_SETTINGS)) },
            act.getString(R.string.btn_home_choice) to { act.startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) })
    }

    /** Opens the DSP app by the stage the embedding test found (EmbedProbe); tests first if needed. */
    private fun openDsp() {
        val a = AppCatalog.dsp(act, settings.dspPackage)
        if (a == null) { chooseDsp(null); return }
        when (EmbedProbe.stage(a.pkg)) {
            EmbedProbe.Stage.UNTESTED -> {
                Toast.makeText(act, act.getString(R.string.embed_testing), Toast.LENGTH_LONG).show()
                EmbedProbe.run(act, a) { (act as? MainActivity)?.rebuildLauncher(); openDsp() }
            }
            EmbedProbe.Stage.VIRTUAL_DISPLAY -> (act as? MainActivity)?.rebuildLauncher()   // shown inside the page
            EmbedProbe.Stage.FREEFORM -> openFreeform(a)
            EmbedProbe.Stage.FALLBACK -> {
                if (!AppCatalog.open(act, a)) Toast.makeText(act, act.getString(R.string.app_start_failed), Toast.LENGTH_LONG).show()
                else BackBar.show(act, app.neokit.logic.Pages.SOUND)
            }
        }
    }

    /** Stage 2: the DSP app in a freeform window over the content part of the page. */
    private fun openFreeform(a: AppCatalog.App) {
        val i = act.packageManager.getLaunchIntentForPackage(a.pkg) ?: return
        val dm = act.resources.displayMetrics
        val bounds = android.graphics.Rect(ui.dp(24), ui.dp(110), dm.widthPixels - ui.dp(24), dm.heightPixels - ui.dp(90))
        val o = android.app.ActivityOptions.makeBasic().setLaunchBounds(bounds)
        runCatching {
            // windowing mode 5 = freeform (hidden API, reflection)
            android.app.ActivityOptions::class.java.getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType).invoke(o, 5)
        }
        runCatching { act.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), o.toBundle()) }
            .onFailure { AppCatalog.open(act, a); BackBar.show(act, app.neokit.logic.Pages.SOUND) }
    }

    fun chooseDsp(button: LinearLayout?) {
        val apps = AppCatalog.dspCandidates(act, settings.dspPackage)
        if (apps.isEmpty()) return
        val chosen = apps.firstOrNull { it.pkg == settings.dspPackage }
        AlertDialog.Builder(act).setTitle(R.string.dsp_choose)
            .setSingleChoiceItems(apps.map { "${it.label} (${it.pkg})" }.toTypedArray(), apps.indexOf(chosen)) { d, which ->
                d.dismiss()
                settings.dspPackage = apps[which].pkg
                (act as? MainActivity)?.rebuildLauncher()
                openDsp()
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    // ---------------------------------------------------------------- Apps
    private fun favs() = AppLists.parse(settings.favouriteApps)
    private fun hidden() = AppLists.parse(settings.hiddenApps)

    /** List comes from the background load; until then a short note, the page is rebuilt when it arrives. */
    fun apps(): View = shell(Hue.apps) { col ->
        val all = AppCatalog.cached()
        if (all == null) {
            AppCatalog.warmUp()
            col.addView(ui.text(act.getString(R.string.apps_loading), 16f, dim = true))
            return@shell
        }
        val pkgs = all.map { it.pkg }
        val byPkg = all.associateBy { it.pkg }
        val favList = AppLists.favourites(pkgs, favs(), hidden())
        if (favList.isNotEmpty()) {
            val f = card(col, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 0 })
            heading(f, IconView.STAR, Hue.ORANGE, act.getString(R.string.sec_favourites))
            grid(f, favList.mapNotNull { byPkg[it] }, inFavs = true)
        }
        col.addView(ui.text(act.getString(R.string.fav_hint), 14f, dim = true), LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(8) })
        val c = card(col, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(12) })
        heading(c, IconView.GRID, Hue.TEAL, act.getString(R.string.sec_all_apps))
        grid(c, AppLists.visible(pkgs, hidden()).mapNotNull { byPkg[it] }, inFavs = false)
    }

    private fun grid(parent: LinearLayout, apps: List<AppCatalog.App>, inFavs: Boolean) {
        val perRow = maxOf(3, (act.resources.displayMetrics.widthPixels - ui.dp(100)) / ui.dp(124))
        val iconPx = ui.dp(58)
        var row: LinearLayout? = null
        var n = 0
        fun newRow() {
            row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
            parent.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(4) })
            n = 0
        }
        if (apps.isNotEmpty()) newRow()
        apps.forEach { a ->
            val cell = LinearLayout(act).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                background = Glass.panel(ui.level, ui.dpf(18))
                setPadding(ui.dp(6), ui.dp(10), ui.dp(6), ui.dp(10))
                isClickable = true; isFocusable = true; isLongClickable = true
                setOnClickListener { if (!AppCatalog.open(act, a)) Toast.makeText(act, R.string.app_start_failed, Toast.LENGTH_LONG).show() }
                setOnLongClickListener { appMenu(a, inFavs); true }
            }
            // icon rendered once to tile size in the background, then cached (memory + disk)
            val tile = settings.glassIcons
            val iv = ImageView(act)
            val cached = AppCatalog.iconBitmap(a, iconPx, tile)
            if (cached != null) iv.setImageBitmap(cached)
            else AppCatalog.iconAsync(a, iconPx, tile) { b -> iv.setImageBitmap(b) }
            cell.addView(iv, LinearLayout.LayoutParams(iconPx, iconPx))
            cell.addView(ui.text(a.label, 14f).apply { gravity = Gravity.CENTER; maxLines = 2 }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(2) })
            row!!.addView(cell, LinearLayout.LayoutParams(0, -2, 1f).apply { if (n > 0) leftMargin = ui.dp(8) })
            if (++n == perRow) newRow()
        }
        // fill the last row, so its cells keep the width of the others
        while (n in 1 until perRow) { row!!.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f).apply { leftMargin = ui.dp(8) }); n++ }
    }

    /** Long press on an app: favourite on/off, move within the favourites, hide. */
    private fun appMenu(a: AppCatalog.App, inFavs: Boolean) {
        val f = favs()
        val isFav = a.pkg in f
        val items = ArrayList<Pair<String, () -> Unit>>()
        items += act.getString(if (isFav) R.string.menu_fav_remove else R.string.menu_fav_add) to { saveFavs(AppLists.toggle(f, a.pkg)) }
        if (isFav && inFavs) {
            val i = f.indexOf(a.pkg)
            if (i > 0) {
                items += act.getString(R.string.menu_move_first) to { saveFavs(AppLists.move(f, a.pkg, -f.size)) }
                items += act.getString(R.string.menu_move_left) to { saveFavs(AppLists.move(f, a.pkg, -1)) }
            }
            if (i < f.size - 1) items += act.getString(R.string.menu_move_right) to { saveFavs(AppLists.move(f, a.pkg, 1)) }
        }
        if (settings.iconPack.isNotEmpty() && settings.iconWatercolor) items += act.getString(R.string.menu_colour) to { chooseColour(a) }
        if (AppLists.canHide(a.pkg, act.packageName)) items += act.getString(R.string.menu_hide) to {
            settings.hiddenApps = AppLists.join(AppLists.toggle(hidden(), a.pkg))
            app.neokit.core.AppLog.i("launcher", "hidden + ${a.pkg}")
            (act as? MainActivity)?.rebuildPage(app.neokit.logic.Pages.APPS)
        }
        AlertDialog.Builder(act).setTitle(a.label)
            .setItems(items.map { it.first }.toTypedArray()) { _, w -> items[w].second() }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    /** Watercolour of one app's icon: automatic (from its original icon) or one of the pigments. */
    private fun chooseColour(a: AppCatalog.App) {
        val colours = Watercolor.pigments
        val names = act.resources.getStringArray(R.array.pigment_names)
        val labels = arrayOf(act.getString(R.string.colour_auto)) + colours.indices.map { names.getOrElse(it) { "#%06X".format(colours[it] and 0xFFFFFF) } }
        AlertDialog.Builder(act).setTitle(a.label).setItems(labels) { _, w ->
            val m = Watercolor.parse(settings.iconColors).toMutableMap()
            if (w == 0) m.remove(a.pkg) else m[a.pkg] = colours[w - 1]
            settings.iconColors = Watercolor.join(m)
            AppCatalog.refreshIcon(a.pkg)
            (act as? MainActivity)?.rebuildPage(app.neokit.logic.Pages.APPS)
        }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun saveFavs(l: List<String>) {
        settings.favouriteApps = AppLists.join(l)
        app.neokit.core.AppLog.i("launcher", "favourites: ${settings.favouriteApps}")
        (act as? MainActivity)?.rebuildPage(app.neokit.logic.Pages.APPS)
    }

    // ---------------------------------------------------------------- Speed
    /** Sub page of the speedometer page (0 tacho, 1 trip, 2 acceleration, 3 OBD2); kept across rebuilds. */
    var dashTab = 0
    val drive by lazy { DrivePages(this, act) }
    /** Page index on screen (MainActivity), so tick() only updates what is visible. */
    var visiblePage = -1

    fun speedometer(): View = shell(Hue.dash) { col ->
        val tabs = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(act.tr("Tacho", "Speed"), "Trip", act.tr("Messung", "Timer"), "OBD2").forEachIndexed { i, name ->
            tabs.addView(ui.pill(name, accent = i == dashTab) { dashTab = i; (act as? MainActivity)?.rebuildPage(app.neokit.logic.Pages.DASH) },
                LinearLayout.LayoutParams(-2, -2).apply { rightMargin = ui.dp(8) })
        }
        col.addView(tabs, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ui.dp(10) })
        drive.clear()
        when (dashTab) { 1 -> drive.trip(col); 2 -> drive.accel(col); 3 -> drive.obd(col); else -> tacho(col) }
    }

    private fun tacho(col: LinearLayout) {
        if (!GpsMeter.hasPermission(act)) {
            val c = card(col, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 0 })
            heading(c, IconView.PIN, Hue.ORANGE, act.getString(R.string.page_dash))
            c.addView(ui.text(act.getString(R.string.gps_allow_hint), 16f, dim = true))
            val b = banner(intArrayOf(Hue.ORANGE, Hue.CORAL), IconView.PIN, act.getString(R.string.gps_allow), "") { askGps() }
            c.addView(b, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(12) })
            return
        }
        val r = side(col).apply { layoutParams = (layoutParams as LinearLayout.LayoutParams).apply { topMargin = 0 } }
        val gc = card(r, LinearLayout.LayoutParams(0, -1, 1.15f)).apply { gravity = Gravity.CENTER_VERTICAL }
        val g = GaugeView(act, settings.gaugeDesign) { id -> settings.gaugeDesign = id; app.neokit.core.AppLog.i("launcher", "gauge design $id") }
        gc.addView(g, LinearLayout.LayoutParams(ui.dp(300), ui.dp(300)).apply { gravity = Gravity.CENTER })
        gauges += g
        val dc = card(r, LinearLayout.LayoutParams(0, -1, 1f).apply { leftMargin = ui.dp(12) })
        heading(dc, IconView.PIN, Hue.ORANGE, act.getString(R.string.page_dash))
        val status = ui.text("", 15f, dim = true).apply { maxLines = 2 }
        dashStatus = status
        val labels = intArrayOf(R.string.dash_dir, R.string.dash_trip, R.string.dash_avg, R.string.dash_max, R.string.dash_alt, R.string.dash_acc, R.string.dash_sats)
        dashRows = labels.map { ui.row(dc, act.getString(it), "—") }.toTypedArray()
        val reset = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            background = Glass.panel(ui.level, ui.dpf(20))
            setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
            isClickable = true
            setOnClickListener { ui.confirm("Trip A", act.tr("Trip A auf null setzen?", "Reset trip A?")) { app.neokit.core.DriveData.resetTrip('a') } }
        }
        reset.addView(IconView(act, IconView.RESET, p.text, 20))
        reset.addView(ui.text(act.getString(R.string.btn_trip_reset), 15f, bold = true), LinearLayout.LayoutParams(-2, -2).apply { leftMargin = ui.dp(8) })
        dc.addView(reset, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(10) })
        dc.addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(8) })
    }

    private fun refreshDash() {
        if (dashRows.isEmpty()) return
        val dirs = intArrayOf(R.string.compass_n, R.string.compass_ne, R.string.compass_e, R.string.compass_se,
            R.string.compass_s, R.string.compass_sw, R.string.compass_w, R.string.compass_nw)
        val b = GpsMeter.bearing
        fun row(i: Int, v: String) { dashRows[i].text = v }
        row(0, if (b < 0) "—" else act.getString(dirs[((b + 22) / 45) % 8]) + "  ($b°)")
        val t = app.neokit.core.DriveData.trips.a
        row(1, "%.1f %s".format(t.distM / 1000, act.getString(R.string.unit_km)))
        row(2, "%.0f %s".format(t.avgKmh, act.getString(R.string.unit_kmh)))
        row(3, "%.0f %s".format(t.maxKmh, act.getString(R.string.unit_kmh)))
        row(4, if (GpsMeter.altitudeM.isNaN()) "—" else "%.0f %s".format(GpsMeter.altitudeM, act.getString(R.string.unit_m)))
        row(5, if (GpsMeter.accuracyM < 0) "—" else "± %.0f %s".format(GpsMeter.accuracyM, act.getString(R.string.unit_m)))
        row(6, "${GpsMeter.satellites}")
    }
}
