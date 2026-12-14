package app.neokit.ui

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.util.AtomicFile
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.neokit.core.DriveData
import app.neokit.core.GpsMeter
import app.neokit.core.MediaListener
import app.neokit.core.ObdManager
import app.neokit.core.WeatherCache
import app.neokit.link.DongleState
import app.neokit.logic.WidgetGrid
import app.neokit.logic.WidgetSpec
import app.neokit.obd.Pid
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A widget view; [refresh] is called once a second, only while the widget page is visible. */
interface LiveWidget { fun refresh() }

/**
 * Widget page: own widgets on a 6×3 grid. Long press → edit mode: drag to move, drag the corner to
 * resize, ✕ removes, "+" adds. The layout is saved atomically after every change.
 */
class WidgetPage(private val lp: LauncherPages, private val act: BaseActivity) {
    private val ui get() = act.ui
    private val grid = WidgetGrid(6, 3)
    private val file = AtomicFile(File(act.filesDir, "widgets.txt"))
    private lateinit var board: Board
    private lateinit var bar: LinearLayout
    private val live = HashMap<Int, View>()
    private var editing = false

    val types = listOf("player", "clock", "weather", "gauge", "trip", "obd", "apps", "sun", "compass")
    private fun name(t: String) = when (t) {
        "player" -> act.tr("Mini-Player", "Mini player"); "clock" -> act.tr("Uhr", "Clock"); "weather" -> act.tr("Wetter", "Weather")
        "gauge" -> act.tr("Mini-Tacho", "Mini speedometer"); "trip" -> act.tr("Mini-Trip", "Mini trip"); "obd" -> act.tr("OBD-Kachel", "OBD tile")
        "apps" -> act.tr("App-Verknüpfungen (Favoriten)", "App shortcuts (favourites)"); "sun" -> act.tr("Sonne auf/unter", "Sunrise/sunset")
        else -> act.tr("Richtung und Höhe", "Heading and altitude")
    }

    fun build(col: LinearLayout) {
        load()
        bar = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        col.addView(bar, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ui.dp(8) })
        board = Board()
        col.addView(board, LinearLayout.LayoutParams(-1, ui.dp(140) * grid.rows))
        showBar()
        rebuild()
    }

    fun tick() { if (!editing) live.values.forEach { (it as? LiveWidget)?.refresh() } }
    fun release() { live.clear() }

    private fun showBar() {
        bar.removeAllViews()
        if (editing) {
            bar.addView(ui.pill("+ Widget", accent = true) { addDialog() }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = ui.dp(8) })
            bar.addView(ui.pill(act.tr("Standard", "Default")) {
                ui.confirm(act.tr("Standard-Widgets", "Default widgets"), act.tr("Aktuelle Anordnung durch die Standard-Widgets ersetzen?", "Replace the layout with the default widgets?")) {
                    grid.widgets.map { it.id }.forEach { grid.remove(it) }; defaults(); save(); rebuild()
                }
            }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = ui.dp(8) })
            bar.addView(ui.pill(act.tr("Fertig", "Done")) { editing = false; showBar(); rebuild() })
            bar.addView(ui.text(act.tr("  Ziehen = verschieben, Ecke = Größe, ✕ = entfernen", "  Drag = move, corner = size, ✕ = remove"), 13f, dim = true))
        } else bar.addView(ui.text(act.tr("Lange drücken zum Bearbeiten", "Long press to edit"), 13f, dim = true))
    }

    private fun addDialog() {
        AlertDialog.Builder(act).setTitle(act.tr("Widget hinzufügen", "Add widget"))
            .setItems(types.map { name(it) }.toTypedArray()) { _, w ->
                val t = types[w]
                val (ww, hh) = when (t) { "player", "apps" -> 3 to 1; "weather" -> 2 to 1; "gauge" -> 2 to 2; else -> 2 to 1 }
                if (grid.add(t, ww, hh, if (t == "obd") Pid.RPM.name else "") == null)
                    android.widget.Toast.makeText(act, act.tr("Kein Platz mehr", "No room left"), android.widget.Toast.LENGTH_SHORT).show()
                save(); rebuild()
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun load() {
        val text = runCatching { String(file.readFully()) }.getOrNull()
        if (text != null) grid.decode(text)
        else defaults()
    }

    /** First start: a full page of useful widgets (6×3). */
    private fun defaults() {
        grid.add("clock", 2, 1); grid.add("player", 4, 1)
        grid.add("gauge", 2, 2); grid.add("weather", 2, 1); grid.add("trip", 2, 1)
        grid.add("sun", 2, 1); grid.add("apps", 2, 1)
    }

    private fun save() {
        val out = runCatching { file.startWrite() }.getOrNull() ?: return
        try { out.write(grid.encode().toByteArray()); file.finishWrite(out) } catch (e: Exception) { file.failWrite(out) }
    }

    private fun rebuild() {
        board.removeAllViews(); live.clear()
        for (s in grid.widgets) {
            val v = create(s)
            val frame = FrameLayout(act).apply {
                background = Glass.panel(ui.level, ui.dpf(20)); tag = s.id
                setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
                isLongClickable = true
                setOnLongClickListener { if (!editing) { editing = true; showBar(); rebuild() }; true }
            }
            frame.addView(v, FrameLayout.LayoutParams(-1, -1))
            if (editing) frame.addView(EditMarks(), FrameLayout.LayoutParams(-1, -1))
            board.addView(frame)
            live[s.id] = v
        }
        live.values.forEach { (it as? LiveWidget)?.refresh() }   // once, also in edit mode
    }

    private fun create(s: WidgetSpec): View = when (s.type) {
        "player" -> PlayerWidget()
        "clock" -> ClockWidget()
        "weather" -> WeatherWidget(s.w)
        "gauge" -> GaugeWidget()
        "trip" -> TripWidget()
        "apps" -> AppsWidget()
        "sun" -> SunWidget()
        "compass" -> CompassWidget()
        else -> ObdTile(s)
    }

    /** Grid container; lays children on their cells and handles editing gestures. */
    @SuppressLint("ViewConstructor")
    private inner class Board : ViewGroup(act) {
        private var dragId = -1
        private var mode = 0            // 1 move, 2 resize
        private var downX = 0f; private var downY = 0f

        init {
            setOnLongClickListener { if (!editing) { editing = true; showBar(); rebuild() }; true }
        }

        fun cellW() = width / grid.cols.toFloat()
        fun cellH() = height / grid.rows.toFloat()

        override fun onMeasure(w: Int, h: Int) {
            val mw = MeasureSpec.getSize(w); val mh = MeasureSpec.getSize(h)
            setMeasuredDimension(mw, mh)
            // cell size from the new measured size (width/height still hold the old layout here)
            val cw = mw / grid.cols.toFloat(); val ch = mh / grid.rows.toFloat()
            val gap = ui.dp(10)
            for (i in 0 until childCount) {
                val c = getChildAt(i); val s = grid.get(c.tag as Int) ?: continue
                c.measure(MeasureSpec.makeMeasureSpec(((s.w * cw).toInt() - gap).coerceAtLeast(0), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(((s.h * ch).toInt() - gap).coerceAtLeast(0), MeasureSpec.EXACTLY))
            }
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            for (i in 0 until childCount) {
                val c = getChildAt(i); val s = grid.get(c.tag as Int) ?: continue
                val x = (s.x * cellW()).toInt(); val y = (s.y * cellH()).toInt()
                c.layout(x, y, x + c.measuredWidth, y + c.measuredHeight)
            }
        }

        override fun onInterceptTouchEvent(e: MotionEvent) = editing

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (!editing) return super.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.x; downY = e.y; dragId = -1
                    for (i in childCount - 1 downTo 0) {
                        val c = getChildAt(i)
                        if (e.x < c.left || e.x > c.right || e.y < c.top || e.y > c.bottom) continue
                        dragId = c.tag as Int
                        val corner = ui.dp(40)
                        mode = when {
                            e.x > c.right - corner && e.y < c.top + corner -> { grid.remove(dragId); save(); rebuild(); dragId = -1; 0 }
                            e.x > c.right - corner && e.y > c.bottom - corner -> 2
                            else -> 1
                        }
                        break
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    val c = children().firstOrNull { it.tag == dragId } ?: return true
                    if (mode == 1) { c.translationX = e.x - downX; c.translationY = e.y - downY }
                    else if (mode == 2) { c.scaleX = 1f; c.pivotX = 0f; c.pivotY = 0f
                        c.scaleX = ((c.width + e.x - downX) / c.width).coerceAtLeast(0.3f); c.scaleY = ((c.height + e.y - downY) / c.height).coerceAtLeast(0.3f) }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val s = grid.get(dragId)
                    val c = children().firstOrNull { it.tag == dragId }
                    if (s != null && c != null) {
                        val dx = Math.round((e.x - downX) / cellW()); val dy = Math.round((e.y - downY) / cellH())
                        val ok = if (mode == 1) grid.move(s.id, s.x + dx, s.y + dy) else grid.resize(s.id, (s.w + dx).coerceAtLeast(1), (s.h + dy).coerceAtLeast(1))
                        c.translationX = 0f; c.translationY = 0f; c.scaleX = 1f; c.scaleY = 1f
                        if (ok) { save(); rebuild() }
                    }
                    dragId = -1; mode = 0
                }
            }
            return true
        }

        private fun children() = (0 until childCount).map { getChildAt(it) }
    }

    /** ✕ top right, resize corner bottom right (edit mode only). */
    private inner class EditMarks : View(act) {
        private val pen = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = ui.dpf(3); color = Hue.CORAL }
        override fun onDraw(c: android.graphics.Canvas) {
            val s = ui.dpf(12); val w = width.toFloat(); val h = height.toFloat()
            c.drawLine(w - 2 * s, s * 0.2f, w - s * 0.2f, 2 * s, pen); c.drawLine(w - s * 0.2f, s * 0.2f, w - 2 * s, 2 * s, pen)
            pen.color = Hue.TEAL
            c.drawLine(w - 2 * s, h - s * 0.2f, w - s * 0.2f, h - 2 * s, pen); c.drawLine(w - s, h - s * 0.2f, w - s * 0.2f, h - s, pen)
            pen.color = Hue.CORAL
        }
    }

    // ------------------------------------------------------------------ widgets
    private inner class ClockWidget : LinearLayout(act), LiveWidget {
        private val time = ui.text("", 44f, bold = true); private val date = ui.text("", 15f, dim = true)
        private var shown = ""
        init { orientation = VERTICAL; gravity = Gravity.CENTER; addView(time); addView(date) }
        override fun refresh() {
            val now = Date()
            val t = SimpleDateFormat("HH:mm", Locale.getDefault()).format(now)
            if (t == shown) return
            shown = t; time.text = t; date.text = SimpleDateFormat("EEEE, d. MMMM", Locale.getDefault()).format(now)
        }
    }

    private inner class PlayerWidget : LinearLayout(act), LiveWidget {
        private val cover = ImageView(act).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        private val title = ui.text("", 17f, bold = true).apply { maxLines = 1 }
        private val artist = ui.text("", 14f, dim = true).apply { maxLines = 1 }
        private val play = IconView(act, IconView.PLAY, Hue.PINK, 26)
        private var shown = ""
        private var lastCover: Bitmap? = null

        init {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(cover, LayoutParams(ui.dp(64), ui.dp(64)))
            val texts = LinearLayout(act).apply { orientation = VERTICAL; setPadding(ui.dp(10), 0, ui.dp(6), 0) }
            texts.addView(title); texts.addView(artist)
            addView(texts, LayoutParams(0, -2, 1f))
            fun btn(icon: View, f: () -> Unit) = FrameLayout(act).apply { addView(icon, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER)); setOnClickListener { f() } }
            addView(btn(IconView(act, IconView.PREV, ui.p.text, 22)) { ctl { it.transportControls.skipToPrevious() } }, LayoutParams(ui.dp(44), ui.dp(52)))
            addView(btn(play) { ctl { c -> if (c.playbackState?.state == PlaybackState.STATE_PLAYING) c.transportControls.pause() else c.transportControls.play() } }, LayoutParams(ui.dp(48), ui.dp(52)))
            addView(btn(IconView(act, IconView.NEXT, ui.p.text, 22)) { ctl { it.transportControls.skipToNext() } }, LayoutParams(ui.dp(44), ui.dp(52)))
        }

        private fun ctl(f: (android.media.session.MediaController) -> Unit) {
            val c = MediaListener.activeController(act)
            if (c != null) { f(c); postDelayed({ refresh() }, 300) }
            else if (!MediaListener.enabled(act)) askAccess()
        }

        private fun askAccess() {
            AlertDialog.Builder(act).setTitle(act.tr("Zugriff für den Mini-Player", "Access for the mini player"))
                .setMessage(act.tr("Damit der Mini-Player Titel und Cover zeigt und steuert, braucht NeoKit „Zugriff auf Benachrichtigungen“. " +
                    "NeoKit liest dabei keine Benachrichtigungen, nur die laufende Wiedergabe. Im nächsten Fenster NeoKit einschalten.",
                    "To show and control what is playing, NeoKit needs notification access. It does not read notifications. Enable NeoKit in the next screen."))
                .setPositiveButton(act.tr("Öffnen", "Open")) { _, _ -> runCatching { act.startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } }
                .setNegativeButton(android.R.string.cancel, null).show()
        }

        override fun refresh() {
            val c = MediaListener.activeController(act)
            val md = c?.metadata
            val t = md?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: DongleState.mediaTitle.ifEmpty { null }
            val a = md?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: DongleState.mediaArtist
            val playing = c?.playbackState?.state == PlaybackState.STATE_PLAYING
            val key = "$t|$a|$playing"
            if (key != shown) {
                shown = key
                title.text = t ?: if (!MediaListener.enabled(act)) act.tr("Antippen: Zugriff erlauben", "Tap: allow access") else act.tr("Keine Wiedergabe", "Nothing playing")
                artist.text = a
                play.icon = if (playing) IconView.PAUSE else IconView.PLAY
                if (t == null && !MediaListener.enabled(act)) title.setOnClickListener { askAccess() }
            }
            val bmp = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            if (bmp !== lastCover) { lastCover = bmp; if (bmp != null) cover.setImageBitmap(bmp) else cover.setImageDrawable(null) }
        }
    }

    private inner class WeatherWidget(private val cols: Int) : LinearLayout(act), LiveWidget {
        private val temp = ui.text("", 34f, bold = true); private val desc = ui.text("", 15f)
        private val age = ui.text("", 13f, dim = true); private val hours = ui.text("", 13f, dim = true)
        init { orientation = VERTICAL; gravity = Gravity.CENTER_VERTICAL; addView(temp); addView(desc); addView(age); if (cols >= 3) addView(hours) }
        override fun refresh() {
            WeatherCache.refreshDirect(act, act.app.settings.weatherDirect)
            val w = WeatherCache.weather
            if (w == null) {
                temp.text = "—"
                desc.text = act.tr("Keine Wetterdaten", "No weather data")
                age.text = if (app.neokit.core.BridgeService.connected) act.tr("Handy verbunden, warte auf Daten", "Phone connected, waiting")
                    else act.tr("Keine Verbindung zum Handy", "No connection to the phone") +
                        (if (!WeatherCache.hasInternet(act)) act.tr(" · kein Internet", " · no internet") else WeatherCache.lastError.let { if (it.isEmpty()) "" else " · $it" })
                return
            }
            val min = (System.currentTimeMillis() - w.at) / 60_000
            temp.text = "%.0f °C".format(w.tempC)
            desc.text = app.neokit.bridge.Weather.text(w.code) + " · %.0f km/h Wind".format(w.windKmh)
            age.text = (if (min < 1) act.tr("gerade eben", "just now") else act.tr("vor $min Min", "$min min ago")) +
                (if (min > 90) act.tr(" · veraltet", " · outdated") else "") + " · " + WeatherCache.via +
                (if (w.source == "open-meteo.com") " · Daten: Open-Meteo.com (CC BY 4.0)" else "") +
                (if (!app.neokit.core.BridgeService.connected && act.app.settings.bridgeEnabled) act.tr(" · keine Verbindung zum Handy", " · no phone connection") else "")
            hours.text = w.hours.filter { it.t > System.currentTimeMillis() }.take(4).joinToString("   ") {
                SimpleDateFormat("HH", Locale.getDefault()).format(Date(it.t)) + "h %.0f°".format(it.tempC)
            }
        }
    }

    private inner class GaugeWidget : FrameLayout(act), LiveWidget {
        private val g = GaugeView(act, "minimal")
        init { addView(g, LayoutParams(-1, -1)) }
        override fun refresh() {
            val obd = ObdManager.values[Pid.SPEED]?.takeIf { ObdManager.connected }
            g.setSpeed(obd ?: GpsMeter.speedKmh, Hue.dash)
        }
    }

    private inner class TripWidget : LinearLayout(act), LiveWidget {
        private val dist = ui.text("", 26f, bold = true); private val more = ui.text("", 14f, dim = true)
        init { orientation = VERTICAL; gravity = Gravity.CENTER_VERTICAL; addView(ui.text("Trip A", 13f, dim = true)); addView(dist); addView(more) }
        override fun refresh() {
            val t = DriveData.trips.a
            dist.text = "%.1f km".format(t.distM / 1000)
            val range = DriveData.trips.rangeKm(ObdManager.avgL100 ?: act.app.settings.consumptionL100)
            more.text = "Ø %.0f km/h · %s".format(t.avgKmh, fmtDuration(t.driveMs)) + (range?.let { " · ≈%.0f km".format(it) } ?: "")
        }
    }

    private inner class ObdTile(private val s: WidgetSpec) : LinearLayout(act), LiveWidget {
        private var pid = runCatching { Pid.valueOf(s.cfg) }.getOrDefault(Pid.RPM)
        private val label = ui.text("", 13f, dim = true); private val value = ui.text("", 28f, bold = true)
        init {
            orientation = VERTICAL; gravity = Gravity.CENTER_VERTICAL; addView(label); addView(value)
            setOnClickListener {
                // tap: next value
                pid = Pid.entries[(pid.ordinal + 1) % Pid.entries.size]
                grid.setCfg(s.id, pid.name); save(); refresh()
            }
        }
        override fun refresh() {
            label.text = "OBD · ${pid.label}"
            val v = ObdManager.values[pid]
            value.text = when {
                !ObdManager.connected -> act.tr("nicht verbunden", "not connected")
                v == null -> act.tr("nicht verfügbar", "not available")
                pid == Pid.VOLTAGE -> "%.1f %s".format(v, pid.unit)
                else -> "%.0f %s".format(v, pid.unit)
            }
        }
    }
    /** Favourite apps as icons (long press on an app in the app list makes it a favourite). */
    private inner class AppsWidget : LinearLayout(act), LiveWidget {
        private var shown = ""
        init { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        override fun refresh() {
            val all = app.neokit.core.AppCatalog.cached() ?: return
            val favs = app.neokit.logic.AppLists.parse(act.app.settings.favouriteApps)
            val list = favs.mapNotNull { f -> all.firstOrNull { it.pkg == f } }.ifEmpty { all.take(4) }
            val key = list.joinToString { it.pkg }
            if (key == shown) return
            shown = key; removeAllViews()
            val px = ui.dp(52)
            for (a in list.take(8)) {
                val iv = ImageView(act).apply { setOnClickListener { app.neokit.core.AppCatalog.open(act, a) } }
                app.neokit.core.AppCatalog.iconBitmap(a, px, true)?.let { iv.setImageBitmap(it) }
                    ?: app.neokit.core.AppCatalog.iconAsync(a, px, true) { b -> iv.post { iv.setImageBitmap(b) } }
                addView(iv, LayoutParams(px, px).apply { rightMargin = ui.dp(10) })
            }
            if (favs.isEmpty()) addView(ui.text(act.tr("Favoriten: App lange drücken", "Favourites: long press an app"), 12f, dim = true))
        }
    }

    /** Sunrise/sunset today from the (last) position. */
    private inner class SunWidget : LinearLayout(act), LiveWidget {
        private val main = ui.text("", 22f, bold = true); private val more = ui.text("", 13f, dim = true)
        private var shownKey = ""
        init { orientation = VERTICAL; gravity = Gravity.CENTER_VERTICAL; addView(ui.text(act.tr("Sonne", "Sun"), 13f, dim = true)); addView(main); addView(more) }
        override fun refresh() {
            val lat = GpsMeter.lastLat; val lon = GpsMeter.lastLon
            val today = java.time.LocalDate.now()
            val key = "$today $lat $lon ${System.currentTimeMillis() / 60_000}"
            if (key == shownKey) return
            shownKey = key
            if (lat == null || lon == null) { main.text = "—"; more.text = act.tr("noch keine Position", "no position yet"); return }
            val d = app.neokit.logic.SunCalc.day(today, lat, lon)
            val f = SimpleDateFormat("HH:mm", Locale.getDefault())
            fun t(ms: Long?) = ms?.let { f.format(Date(it)) } ?: "—"
            main.text = "↑ ${t(d.sunrise)}   ↓ ${t(d.sunset)}"
            val now = System.currentTimeMillis()
            val rise = d.sunrise; val set = d.sunset
            more.text = if (set != null && rise != null && now in rise until set) act.tr("noch ", "") + fmtDuration(set - now) + act.tr(" hell", " of daylight")
                else act.tr("Dämmerung ", "Twilight ") + t(d.civilDawn) + " / " + t(d.civilDusk)
        }
    }

    /** Driving direction (GPS course) and altitude. */
    private inner class CompassWidget : LinearLayout(act), LiveWidget {
        private val dir = ui.text("", 30f, bold = true); private val alt = ui.text("", 14f, dim = true)
        init { orientation = VERTICAL; gravity = Gravity.CENTER_VERTICAL; addView(ui.text(act.tr("Richtung", "Heading"), 13f, dim = true)); addView(dir); addView(alt) }
        override fun refresh() {
            val b = GpsMeter.bearing
            val names = listOf("N", "NO", "O", "SO", "S", "SW", "W", "NW")
            dir.text = if (b < 0) "—" else "${names[((b + 22) % 360) / 45]}  $b°"
            alt.text = if (GpsMeter.altitudeM.isNaN()) act.tr("Höhe —", "Altitude —") else act.tr("Höhe ", "Altitude ") + "%.0f m".format(GpsMeter.altitudeM)
        }
    }
}
