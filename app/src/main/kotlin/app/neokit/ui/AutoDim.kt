package app.neokit.ui

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import app.neokit.core.AppLog
import app.neokit.logic.Dimmer

/**
 * Screen brightness between the day and night level, faded in small steps. Uses the system
 * brightness when NeoKit may write it (WRITE_SETTINGS) and the ROM does not set it itself
 * (checked once: automatic brightness on, or our value overwritten within 2 s). Otherwise only the
 * brightness of NeoKit's own windows is set (works without any permission, only while NeoKit is in front).
 */
object AutoDim {
    enum class Mode { SYSTEM, WINDOW, OFF }

    @Volatile var mode = Mode.WINDOW; private set
    @Volatile var probeText = "nicht geprüft"; private set
    @Volatile var level = -1; private set          // 0..255, -1 = not set
    private var target = -1
    private lateinit var ctx: Context
    private lateinit var settings: app.neokit.core.Settings
    private val main = Handler(Looper.getMainLooper())
    private val windows = ArrayList<Activity>()
    private var probed = false

    fun init(c: Context, s: app.neokit.core.Settings) { ctx = c.applicationContext; settings = s }

    /** [nightness] 0 = day … 1 = night (smooth through twilight). */
    fun apply(nightness: Float) {
        if (!::settings.isInitialized) return
        if (!settings.autoDim) {
            if (mode != Mode.OFF) { mode = Mode.OFF; target = -1; level = -1; windows.forEach { setWindow(it, -1) } }
            return
        }
        if (!probed) probe()
        val day = settings.dimDayPct * 255 / 100; val night = settings.dimNightPct * 255 / 100
        target = Dimmer.brightness(nightness, day, night)
        main.removeCallbacks(step)
        main.post(step)
    }

    /** Fade 4 steps a second towards the target (no hard jump at a theme switch). */
    private val step = object : Runnable {
        override fun run() {
            if (target < 0) return
            val cur = if (level < 0) target else level
            val next = if (kotlin.math.abs(target - cur) <= 6) target else cur + (target - cur) / 4
            write(next)
            if (next != target) main.postDelayed(this, 250)
        }
    }

    private fun write(v: Int) {
        level = v
        if (mode == Mode.SYSTEM) {
            runCatching { Settings.System.putInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, v) }
                .onFailure { mode = Mode.WINDOW; probeText = "Schreiben abgelehnt: ${it.message}" }
        }
        if (mode == Mode.WINDOW) windows.forEach { setWindow(it, v) }
    }

    private fun setWindow(a: Activity, v: Int) {
        val lp = a.window.attributes
        lp.screenBrightness = if (v < 0) -1f else (v / 255f).coerceIn(0.02f, 1f)
        a.window.attributes = lp
    }

    fun attach(a: Activity) { if (a !in windows) windows += a; if (mode == Mode.WINDOW && level >= 0) setWindow(a, level) }
    fun detach(a: Activity) { windows -= a }

    /** Can NeoKit drive the system brightness on this device? */
    fun probe() {
        probed = true
        val cr = ctx.contentResolver
        if (!SystemWrite.granted(ctx)) { mode = Mode.WINDOW; probeText = "keine Berechtigung „Systemeinstellungen ändern“ → nur App-Fenster"; return }
        val auto = runCatching { Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE) }.getOrDefault(0) ==
            Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
        if (auto) { mode = Mode.WINDOW; probeText = "System regelt automatisch (adaptive Helligkeit) → nur App-Fenster"; return }
        val before = runCatching { Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS) }.getOrDefault(-1)
        val test = if (before in 10..250) before + 3 else 128
        val ok = runCatching { Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, test) }.getOrDefault(false)
        if (!ok) { mode = Mode.WINDOW; probeText = "System lehnt Schreiben ab → nur App-Fenster"; return }
        mode = Mode.SYSTEM
        probeText = "Systemhelligkeit wird geprüft …"
        main.postDelayed({
            val after = runCatching { Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS) }.getOrDefault(-1)
            if (after != test && after != level) { mode = Mode.WINDOW; probeText = "ROM setzt die Helligkeit selbst ($test → $after) → nur App-Fenster" }
            else probeText = "Systemhelligkeit (geprüft: Wert bleibt stehen)"
            AppLog.i("dim", "probe: $probeText")
        }, 2_000)
    }

    fun summary() = when (mode) {
        Mode.OFF -> "aus"
        else -> "${if (mode == Mode.SYSTEM) "System" else "App-Fenster"}, Stufe ${if (level < 0) "—" else "${level * 100 / 255} %"} – $probeText"
    }
}
