package app.neokit.ui

import android.app.Activity
import android.os.Build
import android.os.SystemClock
import android.view.Choreographer
import app.neokit.core.AppLog
import app.neokit.logic.FrameLog
import app.neokit.logic.FrameSummary

/**
 * Home-screen measurements for the diagnose screen and the export: frame times of page switches,
 * home screen start time, the Android Auto area check and the DSP embedding stage.
 */
object LauncherStats {
    val switches = FrameLog()
    /** ms from process start to the first drawn home screen (cold start), -1 = not yet. */
    @Volatile var homeDrawnMs = -1L
    /** Text of the last area check (profile vs. real view size). */
    @Volatile var areaText = "—"
    @Volatile var areaOk = true

    private var collecting = false
    private val frames = ArrayList<Long>(64)

    /** Records vsync times for [durationMs] after a page switch starts. Main thread only. */
    fun measureSwitch(act: Activity, durationMs: Long = 450) {
        if (collecting) return
        collecting = true
        frames.clear()
        val end = SystemClock.elapsedRealtime() + durationMs
        val period = 1000f / refreshRate(act)
        val cb = object : Choreographer.FrameCallback {
            override fun doFrame(t: Long) {
                frames += t
                if (SystemClock.elapsedRealtime() < end) Choreographer.getInstance().postFrameCallback(this)
                else {
                    collecting = false
                    val s = FrameSummary.of(frames.toLongArray(), period)
                    switches.add(s)
                    AppLog.d("launcher", "page switch: $s")
                }
            }
        }
        Choreographer.getInstance().postFrameCallback(cb)
    }

    @Suppress("DEPRECATION")
    private fun refreshRate(act: Activity): Float {
        val r = if (Build.VERSION.SDK_INT >= 30) act.display?.refreshRate else act.windowManager.defaultDisplay.refreshRate
        return if (r == null || r < 20f) 60f else r
    }

    fun rows(): List<Pair<String, String>> = listOf(
        "Seitenwechsel (letzter)" to switches.last.toString(),
        "Seitenwechsel (schlechtester)" to switches.worst.toString(),
        "Seitenwechsel gesamt" to "%d, %.1f %% ruckelig".format(switches.switches, switches.jankyPct()),
        "Startbildschirm gezeichnet" to if (homeDrawnMs < 0) "—" else "$homeDrawnMs ms nach Prozessstart",
        "AA-Fläche" to areaText,
        "DSP-Einbettung" to EmbedProbe.summary(),
        "Helligkeit" to AutoDim.summary() + " · Nacht-Anteil %.2f (%s)".format(Night.nightness, Night.activeSource),
        "Fahrdaten" to "%.1f Werte/s aus %s".format(app.neokit.core.DriveData.sampleRateHz, app.neokit.core.DriveData.source),
        "OBD2" to "${app.neokit.core.ObdManager.state}" + (app.neokit.core.ObdManager.session()?.let { " · %.1f Abfragen/s · ${it.supported.size} Werte".format(it.queriesPerSecond) } ?: ""),
        "Handy-Brücke" to app.neokit.core.BridgeService.statusText(),
        "Brücke Test" to app.neokit.core.BridgeService.stats.let { "RFCOMM · Verbindungen ${it.connects} · Abbrüche ${it.drops} · Aufbau ${it.lastSetupMs} ms · RTT ${it.rttText()} · Heartbeats ${it.heartbeats} · Lücke max ${it.maxGapMs / 1000} s · letzte: ${it.lastType.ifEmpty { "—" }}" },
        "Bluetooth" to app.neokit.core.BridgeService.capabilities(),
        "Wetter" to (app.neokit.core.WeatherCache.weather?.let { "vor ${(System.currentTimeMillis() - it.at) / 60000} min über ${app.neokit.core.WeatherCache.via}" } ?: "keine Daten") +
            app.neokit.core.WeatherCache.lastError.let { if (it.isEmpty()) "" else " · $it" },
    )
}
