package app.neokit.ui

import android.content.Context
import android.app.AlertDialog
import android.content.Intent
import android.media.AudioManager
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.widget.FrameLayout
import android.view.View
import app.neokit.R
import app.neokit.core.AppCatalog
import app.neokit.core.GpsMeter
import app.neokit.link.DongleState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The home screen pages beside the Android Auto picture: Sound (volume, the radio's DSP app, music),
 * Apps, Speed (GPS). Each page is a full view; [MainActivity] pages between them and owns the dock.
 * Built with the plain views of [UiBuilder]; live values are refreshed by [tick] while visible.
 */
class LauncherPages(private val act: BaseActivity, private val onPage: (Int) -> Unit, private val askGps: () -> Unit) {
    private val ui get() = act.ui
    private val settings get() = (act.application as app.neokit.NeoKitApp).settings
    private val clockViews = ArrayList<TextView>()
    private val speedViews = ArrayList<TextView>()
    private val volumeBars = ArrayList<VolumeBar>()
    private val mediaViews = ArrayList<TextView>()
    private var dash: Dash? = null

    /** Forget live views (before the pages are rebuilt). */
    fun clear() {
        clockViews.clear(); speedViews.clear(); volumeBars.clear(); mediaViews.clear(); dash = null
    }

    /** Once a second while the home screen is visible. */
    fun tick() {
        val clock = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
        clockViews.forEach { it.text = clock }
        val speed = GpsMeter.speedKmh
        speedViews.forEach { it.text = if (speed >= 0) "${speed.toInt()}" else ""; it.visibility = if (speed >= 0) View.VISIBLE else View.INVISIBLE }
        volumeBars.forEach { it.sync() }
        val title = DongleState.mediaTitle
        mediaViews.forEach {
            it.text = if (title.isEmpty()) act.getString(R.string.music_none)
            else listOf(DongleState.mediaTitle, DongleState.mediaArtist).filter { s -> s.isNotEmpty() }.joinToString(" · ")
        }
        dash?.refresh()
    }

    // ---------------------------------------------------------------- frame
    /** Full page: glass background, top bar (speed · title · clock), scrollable content. */
    private fun shell(titleId: Int, build: (LinearLayout) -> Unit): View {
        val frame = FrameLayout(act).apply { background = Glass.background(ui.level) }
        if (ui.level != Glass.Level.OFF) {
            val deco = FrameLayout(act)
            deco.addView(View(act).apply { background = Glass.blob(ui.p.blobA) },
                FrameLayout.LayoutParams(ui.dp(520), ui.dp(520)).apply { leftMargin = -ui.dp(100); topMargin = -ui.dp(160) })
            deco.addView(View(act).apply { background = Glass.blob(ui.p.blobB) },
                FrameLayout.LayoutParams(ui.dp(560), ui.dp(560), Gravity.END or Gravity.BOTTOM).apply { rightMargin = -ui.dp(140); bottomMargin = -ui.dp(200) })
            Glass.applyBlur(deco, ui.level)
            frame.addView(deco, FrameLayout.LayoutParams(-1, -1))
        }
        val outer = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(ui.dp(20), ui.dp(10), ui.dp(20), ui.dp(6))
        }
        val speed = ui.text("", 26f, bold = true).apply {
            setTextColor(ui.p.accent); gravity = Gravity.CENTER; visibility = View.INVISIBLE
            contentDescription = act.getString(R.string.unit_kmh)
        }
        bar.addView(speed, LinearLayout.LayoutParams(-2, -2))
        speedViews += speed
        bar.addView(ui.text(act.getString(titleId), 24f, bold = true), LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = ui.dp(12) })
        val clock = ui.text("", 24f, bold = true)
        bar.addView(clock)
        clockViews += clock
        outer.addView(bar)
        val scroll = ScrollView(act).apply { isFillViewport = true; isVerticalScrollBarEnabled = false }
        val col = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(20), ui.dp(4), ui.dp(20), ui.dp(96))  // 96: room for the dock
        }
        scroll.addView(col)
        outer.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        frame.addView(outer, FrameLayout.LayoutParams(-1, -1))
        build(col)
        return frame
    }

    /** Bottom bar: the four pages and NeoKit's settings. [current] is drawn highlighted. */
    fun dock(current: Int): View {
        val d = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            background = Glass.panel(ui.level, ui.dpf(22))
            setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8))
        }
        val titles = intArrayOf(R.string.page_auto, R.string.page_sound, R.string.btn_apps, R.string.page_dash)
        titles.forEachIndexed { i, t ->
            d.addView(ui.pill(act.getString(t), accent = i == current, small = true) { onPage(i) },
                LinearLayout.LayoutParams(0, -2, 1.2f).apply { if (i > 0) leftMargin = ui.dp(6) })
        }
        d.addView(ui.pill("⚙", small = true) {
            act.startActivity(Intent(act, SettingsActivity::class.java))
        }, LinearLayout.LayoutParams(ui.dp(64), -2).apply { leftMargin = ui.dp(6) })
        return d
    }

    // ---------------------------------------------------------------- Sound
    private class VolumeBar(val bar: SeekBar, val label: TextView, val am: AudioManager) {
        var dragging = false
        fun sync() {
            if (dragging) return
            val v = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            if (bar.progress != v) bar.progress = v
            label.text = v.toString()
        }
    }

    fun sound(): View = shell(R.string.page_sound) { col ->
        val am = act.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val vol = ui.card(col, act.getString(R.string.sec_volume))
        val head = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        head.addView(ui.text(act.getString(R.string.vol_media)), LinearLayout.LayoutParams(0, -2, 1f))
        val label = ui.text("", bold = true)
        head.addView(label)
        vol.addView(head, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(6) })
        val vb = VolumeBar(SeekBar(act).apply { max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC); minimumHeight = ui.dp(48) }, label, am)
        vb.bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) { label.text = p.toString(); if (fromUser) am.setStreamVolume(AudioManager.STREAM_MUSIC, p, 0) }
            override fun onStartTrackingTouch(s: SeekBar) { vb.dragging = true }
            override fun onStopTrackingTouch(s: SeekBar) { vb.dragging = false }
        })
        vol.addView(vb.bar, LinearLayout.LayoutParams(-1, ui.dp(48)))
        volumeBars += vb
        vb.sync()

        // The radio's DSP app: EQ, balance, ASP. Its settings sit in the car's MCU, so it is opened, not embedded.
        val dsp = ui.card(col, "DSP")
        val app = AppCatalog.dsp(act, settings.dspPackage)
        val open = ui.button(dsp, act.getString(R.string.dsp_open) + (app?.let { " · $it" } ?: ""), accent = true) { openDsp() }
        open.setOnLongClickListener { chooseDsp(open); true }
        dsp.addView(ui.text(if (app == null) act.getString(R.string.dsp_none) else act.getString(R.string.dsp_hint), 14f, dim = true),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(6) })

        val music = ui.card(col, act.getString(R.string.sec_music))
        val track = ui.text(act.getString(R.string.music_none), 16f, dim = true).apply { maxLines = 2 }
        music.addView(track, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ui.dp(4) })
        mediaViews += track
        fun key(code: Int) {
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        }
        ui.buttonRow(music,
            act.getString(R.string.btn_media_prev) to { key(KeyEvent.KEYCODE_MEDIA_PREVIOUS) },
            act.getString(R.string.btn_media_play) to { key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) },
            act.getString(R.string.btn_media_next) to { key(KeyEvent.KEYCODE_MEDIA_NEXT) })

        ui.buttonRow(col, act.getString(R.string.sec_neokit_sound) to { act.startActivity(Intent(act, SettingsActivity::class.java)) },
            act.getString(R.string.btn_system_settings) to { act.startActivity(Intent(Settings.ACTION_SETTINGS)) },
            act.getString(R.string.btn_home_choice) to { act.startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) })
    }

    private fun openDsp() {
        val a = AppCatalog.dsp(act, settings.dspPackage)
        if (a == null) { Toast.makeText(act, act.getString(R.string.dsp_none), Toast.LENGTH_LONG).show(); return }
        if (!AppCatalog.open(act, a)) Toast.makeText(act, act.getString(R.string.app_start_failed), Toast.LENGTH_LONG).show()
    }

    private fun chooseDsp(button: TextView) {
        val apps = AppCatalog.dspCandidates(act, settings.dspPackage)
        if (apps.isEmpty()) return
        val chosen = apps.firstOrNull { it.pkg == settings.dspPackage }
        AlertDialog.Builder(act).setTitle(R.string.dsp_choose)
            .setSingleChoiceItems(apps.map { "${it.label} (${it.pkg})" }.toTypedArray(), apps.indexOf(chosen)) { d, which ->
                d.dismiss()
                settings.dspPackage = apps[which].pkg
                button.text = act.getString(R.string.dsp_open) + " · " + apps[which].label
                AppCatalog.open(act, apps[which])
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    // ---------------------------------------------------------------- Apps
    fun apps(): View = shell(R.string.btn_apps) { col ->
        val all = AppCatalog.launchable(act)
        val favs = settings.favouriteApps.split('|').filter { it.isNotEmpty() }
        if (favs.isNotEmpty()) {
            val f = ui.card(col, act.getString(R.string.sec_favourites))
            grid(f, favs.mapNotNull { p -> all.firstOrNull { it.pkg == p } })
        }
        col.addView(ui.text(act.getString(R.string.fav_hint), 14f, dim = true), LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(8) })
        val a = ui.card(col, act.getString(R.string.sec_all_apps))
        grid(a, all)
    }

    private fun grid(parent: LinearLayout, apps: List<AppCatalog.App>) {
        val perRow = maxOf(3, (act.resources.displayMetrics.widthPixels - ui.dp(80)) / ui.dp(118))
        var row: LinearLayout? = null
        var n = 0
        fun newRow() {
            row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
            parent.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(8) })
            n = 0
        }
        if (apps.isNotEmpty()) newRow()
        apps.forEach { a ->
            val cell = LinearLayout(act).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                background = Glass.panel(ui.level, ui.dpf(16))
                setPadding(ui.dp(6), ui.dp(10), ui.dp(6), ui.dp(10))
                isClickable = true; isFocusable = true; isLongClickable = true
                setOnClickListener { if (!AppCatalog.open(act, a)) Toast.makeText(act, R.string.app_start_failed, Toast.LENGTH_LONG).show() }
                setOnLongClickListener { toggleFavourite(a); true }
            }
            cell.addView(ImageView(act).apply { setImageDrawable(AppCatalog.icon(act, a)) }, LinearLayout.LayoutParams(ui.dp(56), ui.dp(56)))
            cell.addView(ui.text(a.label, 14f).apply { gravity = Gravity.CENTER; maxLines = 2 }, LinearLayout.LayoutParams(-1, -2))
            row!!.addView(cell, LinearLayout.LayoutParams(0, -2, 1f).apply { if (n > 0) leftMargin = ui.dp(8) })
            if (++n == perRow) newRow()
        }
        // fill the last row, so its cells keep the width of the others
        while (n in 1 until perRow) { row!!.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f).apply { leftMargin = ui.dp(8) }); n++ }
    }

    private fun toggleFavourite(a: AppCatalog.App) {
        val favs = settings.favouriteApps.split('|').filter { it.isNotEmpty() }.toMutableList()
        val add = a.pkg !in favs
        if (add) favs += a.pkg else favs -= a.pkg
        app.neokit.core.AppLog.i("launcher", "${if (add) "favourite +" else "favourite -"} ${a.pkg}")
        settings.favouriteApps = favs.joinToString("|")
        (act as? MainActivity)?.rebuildLauncher()
    }

    // ---------------------------------------------------------------- Speed
    private class Dash(val big: TextView, val status: TextView, val rows: Array<TextView>)

    fun speedometer(): View = shell(R.string.page_dash) { col ->
        val head = ui.card(col).apply { gravity = Gravity.CENTER_HORIZONTAL }
        val big = ui.text("--", 110f, bold = true).apply { gravity = Gravity.CENTER }
        head.addView(big, LinearLayout.LayoutParams(-1, -2))
        val unit = ui.text(act.getString(R.string.unit_kmh), 20f, bold = true, dim = true).apply { gravity = Gravity.CENTER }
        head.addView(unit, LinearLayout.LayoutParams(-1, -2))
        val status = ui.text("", 16f, dim = true).apply { gravity = Gravity.CENTER }
        head.addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(4) })

        if (!GpsMeter.hasPermission(act)) {
            val p = ui.card(col)
            p.addView(ui.text(act.getString(R.string.gps_allow_hint), 15f, dim = true))
            ui.button(p, act.getString(R.string.gps_allow), accent = true) { askGps() }
            dash = Dash(big, status, emptyArray())
            return@shell
        }
        val c = ui.card(col)
        val labels = intArrayOf(R.string.dash_dir, R.string.dash_trip, R.string.dash_avg, R.string.dash_max, R.string.dash_alt, R.string.dash_acc, R.string.dash_sats)
        val rows = labels.map { ui.row(c, act.getString(it), "—") }.toTypedArray()
        ui.button(c, act.getString(R.string.btn_trip_reset)) { GpsMeter.resetTrip() }
        dash = Dash(big, status, rows)
    }

    private fun Dash.refresh() {
        if (GpsMeter.speedKmh >= 0) {
            big.text = "${GpsMeter.speedKmh.toInt()}"
            status.text = ""
        } else {
            big.text = "--"
            status.text = when {
                !GpsMeter.hasPermission(act) -> ""
                GpsMeter.lastFixAgeMs < 0 -> act.getString(R.string.gps_search)
                else -> act.getString(R.string.gps_no_fix) + " · " + act.getString(R.string.gps_last_fix, GpsMeter.lastFixAgeMs / 1000)
            }
        }
        if (rows.isEmpty()) return
        val dirs = intArrayOf(R.string.compass_n, R.string.compass_ne, R.string.compass_e, R.string.compass_se,
            R.string.compass_s, R.string.compass_sw, R.string.compass_w, R.string.compass_nw)
        val b = GpsMeter.bearing
        fun row(i: Int, v: String) { rows[i].text = v }
        row(0, if (b < 0) "—" else act.getString(dirs[((b + 22) / 45) % 8]) + "  ($b°)")
        row(1, "%.1f %s".format(GpsMeter.tripKm, act.getString(R.string.unit_km)))
        row(2, "${GpsMeter.avgKmh()} ${act.getString(R.string.unit_kmh)}")
        row(3, "${GpsMeter.maxKmh} ${act.getString(R.string.unit_kmh)}")
        row(4, if (GpsMeter.altitudeM.isNaN()) "—" else "%.0f %s".format(GpsMeter.altitudeM, act.getString(R.string.unit_m)))
        row(5, if (GpsMeter.accuracyM < 0) "—" else "± %.0f %s".format(GpsMeter.accuracyM, act.getString(R.string.unit_m)))
        row(6, "${GpsMeter.satellites}")
    }
}
