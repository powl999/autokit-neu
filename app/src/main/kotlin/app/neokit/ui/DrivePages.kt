package app.neokit.ui

import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import app.neokit.core.DriveData
import app.neokit.logic.Pages
import app.neokit.core.GpsMeter
import app.neokit.core.ObdManager
import app.neokit.logic.AccelTimer
import app.neokit.logic.SpeedSource
import app.neokit.logic.Trip
import app.neokit.obd.DtcText
import app.neokit.obd.ObdSession
import app.neokit.obd.Pid
import app.neokit.obd.Trend
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Sub pages of the speedometer page: trip computer, acceleration timer, OBD2. Each builds its views
 * once and [tick] (once a second, only for the visible one) updates texts that changed.
 */
class DrivePages(private val lp: LauncherPages, private val act: BaseActivity) {
    private val ui get() = act.ui
    private val settings get() = act.app.settings
    private var updater: (() -> Unit)? = null

    fun tick() { updater?.invoke() }
    fun clear() { updater = null }

    /** Current speed from the best source, or -1. */
    private fun speedNow(): Float = ObdManager.values[Pid.SPEED]?.takeIf { ObdManager.connected } ?: GpsMeter.speedKmh

    // ------------------------------------------------------------------ trip
    fun trip(col: LinearLayout) {
        val row = lp.side(col).apply { layoutParams = (layoutParams as LinearLayout.LayoutParams).apply { topMargin = 0 } }
        val fields = ArrayList<Pair<() -> Trip, Array<TextView>>>()
        for ((i, def) in listOf(Triple('a', "Trip A", { DriveData.trips.a }), Triple('b', "Trip B", { DriveData.trips.b }),
            Triple('s', act.tr("Seit Start", "Since start"), { DriveData.trips.session })).withIndex()) {
            val c = lp.card(row, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) leftMargin = ui.dp(10) })
            lp.heading(c, IconView.PIN, Hue.ORANGE, def.second)
            val labels = listOf(act.tr("Strecke", "Distance"), act.tr("Fahrzeit", "Driving"), act.tr("Standzeit", "Standing"),
                act.tr("Ø", "Avg"), act.tr("Höchst", "Max"))
            fields += def.third to labels.map { ui.row(c, it, "—") }.toTypedArray()
            c.addView(ui.text(act.tr("Lange drücken: zurücksetzen", "Long press: reset"), 12f, dim = true))
            c.isLongClickable = true
            c.setOnLongClickListener {
                ui.confirm(def.second, act.tr("${def.second} auf null setzen?", "Reset ${def.second}?")) { DriveData.resetTrip(def.first) }
                true
            }
        }
        val rc = lp.card(col, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(12) })
        lp.heading(rc, IconView.GAUGE, Hue.CORAL, act.tr("Reichweite (Schätzung)", "Range (estimate)"))
        val range = ui.row(rc, act.tr("Reichweite", "Range"), "—")
        val tank = ui.row(rc, act.tr("Tankinhalt (eingetragen)", "Tank (entered)"), "—")
        val cons = ui.row(rc, act.tr("Verbrauch", "Consumption"), "—")
        val source = ui.row(rc, act.tr("Geschwindigkeit aus", "Speed from"), "—")
        ui.buttonRow(rc, act.tr("Tankinhalt eintragen", "Enter tank content") to {
            ui.ask(act.tr("Liter im Tank", "Litres in the tank"), "", numeric = true) { v -> v.replace(',', '.').toFloatOrNull()?.let { DriveData.setTank(it) } }
        }, act.tr("Verbrauch einstellen", "Set consumption") to {
            ui.ask(act.tr("Durchschnitt l/100 km", "Average l/100 km"), settings.consumptionL100.toString(), numeric = true) { v ->
                v.replace(',', '.').toFloatOrNull()?.let { settings.consumptionL100 = it }
            }
        })
        updater = {
            for ((get, tv) in fields) {
                val t = get()
                tv[0].text = "%.1f km".format(t.distM / 1000)
                tv[1].text = fmtDuration(t.driveMs); tv[2].text = fmtDuration(t.standMs)
                tv[3].text = "%.0f km/h".format(t.avgKmh); tv[4].text = "%.0f km/h".format(t.maxKmh)
            }
            val obdCons = ObdManager.avgL100
            val c = obdCons ?: settings.consumptionL100
            cons.text = "%.1f l/100 km (%s)".format(c, if (obdCons != null) "OBD2" else act.tr("eingestellt", "set"))
            tank.text = if (DriveData.trips.tankL > 0) "%.0f l, seitdem %.0f km".format(DriveData.trips.tankL, DriveData.trips.sinceFillM / 1000) else "—"
            range.text = DriveData.trips.rangeKm(c)?.let { "≈ %.0f km".format(it) } ?: act.tr("Tankinhalt eintragen", "enter tank content")
            source.text = if (DriveData.source == SpeedSource.OBD) "OBD2" else "GPS"
        }
        updater!!()
    }

    // ------------------------------------------------------------------ acceleration
    private var kind = "0-100"

    fun accel(col: LinearLayout) {
        warnIfNeeded()
        val top = lp.card(col, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 0 })
        lp.heading(top, IconView.GAUGE, Hue.CORAL, act.tr("Beschleunigung", "Acceleration"))
        top.addView(ui.text(act.tr("Nur auf abgesperrter Strecke!", "Closed roads only!"), 15f, bold = true).apply { setTextColor(Hue.CORAL) })
        val kinds = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        val pills = DriveData.kinds.keys.map { k -> k to ui.pill("$k km/h", accent = k == kind, small = true) { kind = k; act.rerenderDash() } }
        pills.forEach { (_, p) -> kinds.addView(p, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = ui.dp(8) }) }
        top.addView(kinds)
        val state = ui.text("", 34f, bold = true).apply { gravity = Gravity.CENTER }
        top.addView(state, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(8) })
        val hint = ui.text("", 14f, dim = true).apply { gravity = Gravity.CENTER }
        top.addView(hint)
        val arm = ui.button(top, act.tr("Messung vorbereiten", "Prepare measurement"), accent = true) {
            ui.confirm(act.tr("Messung starten", "Start measurement"), act.tr("Nur auf abgesperrter Strecke, nie im Straßenverkehr. Die Messung startet automatisch beim Anfahren.",
                "Only on a closed track, never in traffic. Timing starts when you pull away.")) { DriveData.arm(kind) }
        }
        val stop = ui.button(top, act.tr("Messung beenden", "End measurement")) { DriveData.disarm() }
        val curve = SparkView(act)
        top.addView(curve, LinearLayout.LayoutParams(-1, ui.dp(90)).apply { topMargin = ui.dp(8) })
        val res = lp.card(col, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(12) })
        lp.heading(res, IconView.STAR, Hue.ORANGE, act.tr("Ergebnisse", "Results"))
        val list = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        res.addView(list)
        var shown = -1
        updater = {
            val v = speedNow()
            val standing = v in 0f..1f
            val tm = DriveData.timer
            // controls only while standing; while driving only the result is shown
            arm.isEnabled = standing && (tm == null || tm.state != AccelTimer.State.RUNNING); arm.alpha = if (arm.isEnabled) 1f else 0.4f
            stop.visibility = if (tm != null && standing) View.VISIBLE else View.GONE
            state.text = when {
                tm == null -> if (v < 0) act.tr("Kein Tempo-Signal", "No speed signal") else act.tr("Aus", "Off")
                tm.state == AccelTimer.State.IDLE -> act.tr("Anhalten …", "Stop the car …")
                tm.state == AccelTimer.State.READY -> act.tr("Bereit – losfahren", "Ready – go")
                tm.state == AccelTimer.State.RUNNING -> "%.0f km/h".format(v)
                tm.state == AccelTimer.State.DONE -> "%.2f s".format(tm.resultMs / 1000.0)
                else -> act.tr("Abgebrochen: ", "Aborted: ") + tm.abortReason
            }
            hint.text = if (DriveData.simActive) act.tr("Quelle: OBD-Simulator – nur zum Ausprobieren, zählt nicht als Bestwert", "Source: OBD simulator – for trying only, not counted as best")
            else if (DriveData.source == SpeedSource.OBD) act.tr("Quelle OBD2: genauer (%.0f Werte/s)", "Source OBD2: more precise (%.0f values/s)").format(DriveData.sampleRateHz)
            else act.tr("Quelle GPS (~%.0f Werte/s): nur grob, etwa ±0,5 s", "Source GPS (~%.0f/s): rough only, about ±0.5 s").format(DriveData.sampleRateHz)
            tm?.let { curve.set(it.curve, DriveData.kinds[DriveData.timerKind]?.second ?: 100f) }
            val all = DriveData.resultsCopy()
            if (all.size != shown) {
                shown = all.size
                list.removeAllViews()
                val df = SimpleDateFormat("dd.MM.yy HH:mm", Locale.getDefault())
                DriveData.kinds.keys.forEach { k ->
                    DriveData.best(k)?.let { b -> ui.row(list, act.tr("Bestwert $k", "Best $k"), "%.2f s (%s)".format(b.ms / 1000.0, df.format(Date(b.at)))) }
                }
                all.take(12).forEach { r ->
                    ui.row(list, "${r.kind}  ${df.format(Date(r.at))}", "%.2f s · %s".format(r.ms / 1000.0, when (r.source) { SpeedSource.OBD -> "OBD2"; SpeedSource.SIM -> "Simulator"; else -> "GPS" }))
                }
                if (all.isEmpty()) list.addView(ui.text(act.tr("Noch keine Messung.", "No measurement yet."), 14f, dim = true))
            }
        }
        updater!!()
    }

    /** At the first open and once per app start. */
    private fun warnIfNeeded() {
        if (warnedThisRun) return
        warnedThisRun = true
        settings.accelWarned = true
        AlertDialog.Builder(act).setTitle(act.tr("Achtung", "Warning"))
            .setMessage(act.tr("Beschleunigungsmessungen nur auf abgesperrter Strecke, nie im Straßenverkehr. " +
                "Bedienung nur im Stand. Die Werte aus GPS sind nur grob genau.",
                "Acceleration runs only on closed roads, never in traffic. Operate only while standing. GPS values are rough."))
            .setPositiveButton(act.tr("Verstanden", "Understood"), null).setCancelable(false).show()
    }

    // ------------------------------------------------------------------ OBD2
    /** One live tile: coloured label, big value with unit, min/max of the shown window and a graph. */
    private class Tile(val value: TextView, val sub: TextView, val range: TextView, val dot: View, val graph: TrendGraph,
                       val trend: Trend, val read: (Map<Pid, Float>) -> Float?, val fmt: (Float) -> String,
                       val subFmt: ((Float) -> String)?, val color: (Float) -> Int)

    /** Glass card of fixed height, so a sub line never makes one tile taller than its neighbours. */
    private fun tile(row: LinearLayout, first: Boolean, label: String, unit: String, read: (Map<Pid, Float>) -> Float?,
                     fmt: (Float) -> String, subFmt: ((Float) -> String)? = null, color: (Float) -> Int): Tile {
        val c = lp.card(row, LinearLayout.LayoutParams(0, ui.dp(150), 1f).apply { if (!first) leftMargin = ui.dp(10) })
        c.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(10))
        val head = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val dot = View(act).apply { background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL } }
        head.addView(dot, LinearLayout.LayoutParams(ui.dp(8), ui.dp(8)).apply { rightMargin = ui.dp(8) })
        head.addView(ui.text(label, 13f, bold = true, dim = true), LinearLayout.LayoutParams(0, -2, 1f))
        val range = ui.text("", 11f, dim = true)
        head.addView(range)
        c.addView(head)
        val vrow = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
        val value = ui.text("—", 34f, bold = true).apply { includeFontPadding = false }
        vrow.addView(value)
        vrow.addView(ui.text(unit, 14f, dim = true), LinearLayout.LayoutParams(-2, -2).apply { leftMargin = ui.dp(6); bottomMargin = ui.dp(4) })
        val sub = ui.text("", 13f, dim = true)
        vrow.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f))
        vrow.addView(sub, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = ui.dp(4) })
        c.addView(vrow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(4) })
        val graph = TrendGraph(act)
        c.addView(graph, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = ui.dp(6) })
        return Tile(value, sub, range, dot, graph, Trend(), read, fmt, subFmt, color)
    }

    fun obd(col: LinearLayout) {
        // compact status line: icon, title, coloured state chip, adapter on the right
        val c = lp.card(col, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 0 })
        c.setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(10))
        val head = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(IconView(act, IconView.SLIDERS, Hue.TEAL, 22), LinearLayout.LayoutParams(ui.dp(26), ui.dp(26)))
        head.addView(ui.text("OBD2", 17f, bold = true), LinearLayout.LayoutParams(-2, -2).apply { leftMargin = ui.dp(10) })
        val stDot = View(act).apply { background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL } }
        head.addView(stDot, LinearLayout.LayoutParams(ui.dp(10), ui.dp(10)).apply { leftMargin = ui.dp(16) })
        val st = ui.text("—", 15f)
        head.addView(st, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = ui.dp(8) })
        val tr = ui.text("—", 13f, dim = true)
        head.addView(tr)
        c.addView(head)
        if (!settings.obdEnabled) {
            c.addView(ui.text(act.tr("OBD2 ist aus. Einschalten und Adapter wählen: Einstellungen › OBD2.",
                "OBD2 is off. Switch on and choose the adapter: Settings › OBD2."), 14f, dim = true),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(8) })
            ui.button(c, act.tr("Mit Simulator ausprobieren", "Try with simulator")) {
                settings.obdTransport = "mock"; settings.obdEnabled = true; ObdManager.start(); act.rerenderDash()
            }
        }

        // the most important values as tiles (3 × 2, fits one screen), each with a graph of the last ~90 s
        val grid = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        col.addView(grid, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(10) })
        val tiles = ArrayList<Tile>()
        val r0 = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        grid.addView(r0, LinearLayout.LayoutParams(-1, -2))
        tiles += tile(r0, true, act.tr("Drehzahl", "Engine speed"), "1/min", { v -> v[Pid.RPM] }, { "%.0f".format(it) },
            color = { if (it > 5500) Hue.CORAL else Hue.ORANGE })
        tiles += tile(r0, false, act.tr("Leistung (geschätzt)", "Power (estimate)"), "kW",
            { v -> ObdManager.fuel().powerKw(v) }, { "%.0f".format(it) }, { "≈ %.0f PS".format(it * 1.3595f) }, color = { Hue.PINK })
        tiles += tile(r0, false, act.tr("Geschwindigkeit", "Speed"), "km/h", { v -> v[Pid.SPEED] }, { "%.0f".format(it) },
            color = { Hue.BLUE })
        val r1 = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        grid.addView(r1, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(10) })
        tiles += tile(r1, true, act.tr("Motorlast", "Engine load"), "%", { v -> v[Pid.LOAD] }, { "%.0f".format(it) },
            color = { Hue.VIOLET })
        tiles += tile(r1, false, act.tr("Kühlmittel", "Coolant"), "°C", { v -> v[Pid.COOLANT] }, { "%.0f".format(it) },
            { act.tr(if (it < 60) "kalt" else if (it > 105) "heiß!" else "warm", if (it < 60) "cold" else if (it > 105) "hot!" else "warm") },
            color = { if (it < 60) Hue.SKY else if (it > 105) Hue.CORAL else Hue.TEAL })
        tiles += tile(r1, false, act.tr("Batterie", "Battery"), "V", { v -> v[Pid.VOLTAGE] }, { "%.1f".format(it) },
            { act.tr(if (it < 12.2f) "schwach" else if (it > 15f) "zu hoch?" else if (it > 13.2f) "lädt" else "ok", if (it < 12.2f) "low" else if (it > 15f) "too high?" else if (it > 13.2f) "charging" else "ok") },
            color = { if (it < 12.2f || it > 15f) Hue.CORAL else Hue.TEAL })

        // the rest: two columns of compact rows
        val rest = lp.card(col, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(10) })
        lp.heading(rest, IconView.GAUGE, Hue.TEAL, act.tr("Weitere Werte", "More values"))
        val cols = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        rest.addView(cols)
        val left = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        val right = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        cols.addView(left, LinearLayout.LayoutParams(0, -2, 1f))
        cols.addView(right, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = ui.dp(24) })
        val cons = ui.row(left, act.tr("Verbrauch (Schätzung)", "Consumption (estimate)"), "—")
        val tiled = setOf(Pid.RPM, Pid.SPEED, Pid.LOAD, Pid.COOLANT, Pid.VOLTAGE)   // these are tiles now
        val rows = HashMap<Pid, TextView>()

        val dtc = lp.card(col, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(10) })
        lp.heading(dtc, IconView.PIN, Hue.CORAL, act.tr("Fehlercodes", "Trouble codes"))
        val dtcList = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        dtc.addView(dtcList)
        ui.buttonRow(dtc, act.tr("Fehlercodes lesen", "Read codes") to { readCodes(dtcList) },
            act.tr("Fehlercodes löschen …", "Clear codes …") to { clearCodes(dtcList) })

        var wasConnected = false
        updater = {
            val state = ObdManager.state
            st.text = stateText(state) + if (ObdManager.detail.isNotEmpty()) " – ${ObdManager.detail}" else ""
            (stDot.background as android.graphics.drawable.GradientDrawable).setColor(when (state) {
                ObdSession.State.RUNNING -> Hue.TEAL
                ObdSession.State.CONNECTING, ObdSession.State.INIT, ObdSession.State.RECONNECT_WAIT -> Hue.ORANGE
                ObdSession.State.FAILED -> Hue.CORAL
                else -> ui.p.textDim
            })
            tr.text = when (settings.obdTransport) { "bt" -> "Bluetooth ${settings.obdAddress}"; "wifi" -> "WLAN ${settings.obdAddress}"; else -> act.tr("Simulator", "Simulator") } +
                (ObdManager.session()?.let { if (it.queriesPerSecond > 0) " · %.0f/s".format(it.queriesPerSecond) else "" } ?: "")
            val v = ObdManager.values
            val connected = ObdManager.connected
            if (connected != wasConnected) {          // after a reconnect the old curves would mislead
                if (!connected) tiles.forEach { it.trend.clear() }
                wasConnected = connected
            }
            for (t in tiles) {
                val x = t.read(v)
                val color = if (x != null) t.color(x) else ui.p.textDim
                if (x != null) t.trend.add(x)
                val s = t.trend.series()
                t.graph.set(s, color)
                (t.dot.background as android.graphics.drawable.GradientDrawable).setColor(color)
                t.value.text = if (x != null) t.fmt(x) else "—"
                t.sub.text = if (x != null && t.subFmt != null) t.subFmt(x) else ""
                t.range.text = if (s.size >= 2) "${t.fmt(s.min())} – ${t.fmt(s.max())}" else ""
            }
            for (p in Pid.entries) {
                val value = v[p] ?: continue
                if (p in tiled) continue
                val tv = rows.getOrPut(p) { ui.row(if ((rows.size + 1) % 2 == 0) right else left, p.label, "") }
                tv.text = if (p == Pid.FUEL_RATE) "%.1f %s".format(value, p.unit) else "%.0f %s".format(value, p.unit)
            }
            val lph = ObdManager.fuel().litresPerHour(v)
            cons.text = lph?.let { l ->
                val kmh = v[Pid.SPEED] ?: 0f
                if (kmh >= 5) "%.1f l/100 km".format(l / kmh * 100) else "%.1f l/h".format(l)
            } ?: "—"
        }
        updater!!()
    }

    private fun stateText(s: ObdSession.State) = when (s) {
        ObdSession.State.STOPPED -> act.tr("aus", "off")
        ObdSession.State.CONNECTING -> act.tr("verbindet …", "connecting …")
        ObdSession.State.INIT -> act.tr("Initialisierung …", "initialising …")
        ObdSession.State.RUNNING -> act.tr("verbunden", "connected")
        ObdSession.State.RECONNECT_WAIT -> act.tr("Verbindung verloren", "connection lost")
        ObdSession.State.FAILED -> act.tr("Fehler", "error")
    }

    private fun readCodes(list: LinearLayout) {
        val s = ObdManager.session() ?: return
        list.removeAllViews()
        list.addView(ui.text(act.tr("Lese …", "Reading …"), 14f, dim = true))
        s.readDtcs { stored, pending, err ->
            act.runOnUiThread {
                list.removeAllViews()
                if (err != null) { list.addView(ui.text(act.tr("Fehler: ", "Error: ") + err, 14f)); return@runOnUiThread }
                if (stored.isNullOrEmpty() && pending.isNullOrEmpty()) list.addView(ui.text(act.tr("Keine Fehlercodes gespeichert.", "No codes stored."), 15f))
                stored?.forEach { ui.row(list, it, DtcText.of(it)) }
                pending?.forEach { ui.row(list, "$it (${act.tr("vorläufig", "pending")})", DtcText.of(it)) }
            }
        }
    }

    /** Double confirmation with a clear warning; clearing is the only command that changes anything in the car. */
    private fun clearCodes(list: LinearLayout) {
        val s = ObdManager.session() ?: return
        if ((ObdManager.values[Pid.SPEED] ?: 0f) > 0f) {   // only while standing (ignition on, ideally engine off)
            list.removeAllViews(); list.addView(ui.text(act.tr("Nur im Stand möglich (Zündung an, Motor am besten aus).", "Only while standing (ignition on, engine preferably off)."), 14f, dim = true)); return
        }
        ui.confirm(act.tr("Fehlercodes löschen?", "Clear trouble codes?"), act.tr(
            "Löscht gespeicherte Fehlercodes und die Motorkontrollleuchte. Dabei gehen auch Prüfbereitschafts-Daten verloren " +
                "(z. B. für die Abgasuntersuchung). Die Ursache wird damit nicht behoben.",
            "Clears stored codes and the check engine light. Readiness data is lost too. The cause is not fixed.")) {
            ui.confirm(act.tr("Wirklich löschen?", "Really clear?"), act.tr("Zweite Bestätigung: Codes jetzt löschen.", "Second confirmation: clear now.")) {
                s.clearDtcs(confirmed = true) { ok, msg ->
                    act.runOnUiThread {
                        list.removeAllViews()
                        list.addView(ui.text(if (ok) act.tr("Gelöscht.", "Cleared.") else act.tr("Nicht gelöscht: ", "Not cleared: ") + msg, 15f))
                    }
                }
            }
        }
    }

    companion object { private var warnedThisRun = false }
}

/** Small speed curve of a measurement; drawn only when the data changes. */
class SparkView(ctx: Context) : View(ctx) {
    private var pts: List<Pair<Long, Float>> = emptyList()
    private var top = 100f
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f; color = Hue.CORAL }
    private val path = Path()

    fun set(p: List<Pair<Long, Float>>, max: Float) {
        if (p.size == pts.size && max == top) return
        pts = p; top = max; invalidate()
    }

    override fun onDraw(c: Canvas) {
        if (pts.size < 2) return
        val tMax = pts.last().first.coerceAtLeast(1)
        path.reset()
        pts.forEachIndexed { i, (t, v) ->
            val x = t.toFloat() / tMax * width; val y = height - (v / top).coerceIn(0f, 1f) * height
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        c.drawPath(path, line)
    }
}

/** Trend graph of an OBD2 tile: filled area and line of the newest values, auto-scaled. */
class TrendGraph(ctx: Context) : View(ctx) {
    private var pts: List<Float> = emptyList()
    private var color = Hue.TEAL
    private val dp = ctx.resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2.5f * dp; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val area = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val path = Path()
    private val fillPath = Path()

    fun set(p: List<Float>, c: Int = color) {
        if (p == pts && c == color) return
        pts = p; color = c
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        if (pts.size < 2 || width < 4 || height < 4) return
        val lo = pts.min(); val hi = pts.max()
        val span = maxOf(hi - lo, 0.5f)          // a flat line still gets some room; never divide by zero
        val from = lo - span * 0.15f; val to = hi + span * 0.15f
        val pad = line.strokeWidth                // the line and the end dot stay inside the view
        val w = width - 2 * pad; val h = height - 2 * pad
        val n = pts.size
        path.reset(); fillPath.reset()
        var lx = 0f; var ly = 0f
        for (i in 0 until n) {
            val x = pad + i.toFloat() / (n - 1) * w
            val y = pad + h - (pts[i] - from) / (to - from) * h
            if (i == 0) { path.moveTo(x, y); fillPath.moveTo(x, height.toFloat()); fillPath.lineTo(x, y) }
            else { path.lineTo(x, y); fillPath.lineTo(x, y) }
            lx = x; ly = y
        }
        fillPath.lineTo(lx, height.toFloat()); fillPath.close()
        val rgb = color and 0x00FFFFFF
        area.shader = android.graphics.LinearGradient(0f, 0f, 0f, height.toFloat(),
            rgb or (0x66 shl 24), rgb, android.graphics.Shader.TileMode.CLAMP)
        line.color = color; dot.color = color
        c.drawPath(fillPath, area)
        c.drawPath(path, line)
        c.drawCircle(lx, ly, 3.5f * dp, dot)
    }
}

/** Rebuild the speedometer page (sub page switch). */
fun BaseActivity.rerenderDash() { (this as? MainActivity)?.rebuildPage(Pages.DASH) }
