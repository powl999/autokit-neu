package app.neokit.ui

import android.app.Activity
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.MotionEvent
import app.neokit.NeoKitApp
import app.neokit.core.AppCatalog
import app.neokit.core.AppLog

/**
 * Feasibility test for showing another app (the radio's DSP app) inside a launcher page.
 * Stage 1: own VirtualDisplay, start the app on it, forward touches (needs the app to allow being
 * embedded and input injection, which normal apps usually do not get).
 * Stage 2: freeform window with fixed bounds (only if the ROM enables freeform windows).
 * Stage 3 (fallback): open the app normally plus an always reachable back bar ([BackBar]).
 * The first stage that works is stored with the device fingerprint and shown in the diagnose screen.
 */
object EmbedProbe {
    enum class Stage { UNTESTED, VIRTUAL_DISPLAY, FREEFORM, FALLBACK }

    private const val KEY_STAGE = "embedStage"
    private const val KEY_REPORT = "embedReport"
    private const val KEY_DEVICE = "embedDevice"
    private const val KEY_APP = "embedApp"
    private lateinit var app: NeoKitApp

    fun init(a: NeoKitApp) { app = a }

    private val prefs get() = app.settings.prefs

    /** Result for this device and app; a ROM update or another DSP app means: test again. */
    fun stage(pkg: String): Stage {
        if (prefs.getString(KEY_DEVICE, "") != Build.FINGERPRINT || prefs.getString(KEY_APP, "") != pkg) return Stage.UNTESTED
        return runCatching { Stage.valueOf(prefs.getString(KEY_STAGE, "UNTESTED")!!) }.getOrDefault(Stage.UNTESTED)
    }

    fun report(): String = prefs.getString(KEY_REPORT, "") ?: ""

    fun summary(): String {
        if (!::app.isInitialized) return "—"
        val s = runCatching { Stage.valueOf(prefs.getString(KEY_STAGE, "UNTESTED")!!) }.getOrDefault(Stage.UNTESTED)
        val p = prefs.getString(KEY_APP, "") ?: ""
        return when (s) {
            Stage.UNTESTED -> "nicht getestet"
            Stage.VIRTUAL_DISPLAY -> "Stufe 1 (eigenes Display) – $p"
            Stage.FREEFORM -> "Stufe 2 (Freiform-Fenster) – $p"
            Stage.FALLBACK -> "Stufe 3 (Vordergrund + Rück-Leiste) – $p"
        }
    }

    private fun save(stage: Stage, pkg: String, lines: List<String>) {
        prefs.edit().putString(KEY_STAGE, stage.name).putString(KEY_APP, pkg).putString(KEY_DEVICE, Build.FINGERPRINT)
            .putString(KEY_REPORT, lines.joinToString("\n")).apply()
        AppLog.i("embed", "result $stage for $pkg:\n" + lines.joinToString("\n"))
    }

    /** Freeform windows: device feature and the developer switch (Settings.Global "enable_freeform_support"). */
    fun freeformAvailable(ctx: Context): Pair<Boolean, String> {
        val feature = ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT)
        val dev = runCatching { Settings.Global.getInt(ctx.contentResolver, "enable_freeform_support", 0) }.getOrDefault(0) == 1
        val multi = ctx.packageManager.hasSystemFeature("android.software.activities_on_secondary_displays")
        return (feature || dev) to "Freiform-Feature=$feature, enable_freeform_support=$dev, Activities auf Zweit-Displays=$multi"
    }

    /**
     * Runs the stages in order and calls [done] on the main thread. Stage 1 starts the app on a hidden
     * display; if the system puts it on the main screen instead, NeoKit comes back to the front.
     */
    fun run(act: Activity, target: AppCatalog.App, done: (Stage) -> Unit) {
        val lines = ArrayList<String>()
        lines += "Gerät: ${Build.MANUFACTURER} ${Build.MODEL}, API ${Build.VERSION.SDK_INT}"
        lines += "App: ${target.label} (${target.pkg}/${target.cls})"
        val main = Handler(Looper.getMainLooper())
        val launch = act.packageManager.getLaunchIntentForPackage(target.pkg)
            ?: Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(target.pkg, target.cls)
        val info = runCatching { act.packageManager.getActivityInfo(launch.component!!, 0) }.getOrNull()
        val embedded = info != null && (info.flags and 0x80000000.toInt()) != 0   // ActivityInfo.FLAG_ALLOW_EMBEDDED (hidden constant)
        lines += "Activity erlaubt Einbettung (allowEmbedded): ${if (info == null) "unbekannt" else embedded}"

        // ---- stage 1: own virtual display
        val dm = act.getSystemService(DisplayManager::class.java)
        val w = 800; val h = 480
        val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        var vd: VirtualDisplay? = null
        var launched = false
        try {
            vd = dm.createVirtualDisplay("neokit-embed-probe", w, h, act.resources.displayMetrics.densityDpi, reader.surface, 0)
            lines += "1: VirtualDisplay erzeugt (id ${vd.display.displayId})"
            val opts = ActivityOptions.makeBasic().setLaunchDisplayId(vd.display.displayId)
            act.startActivity(Intent(launch).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK), opts.toBundle())
            launched = true
            lines += "1: startActivity auf dem Display ohne Fehler"
        } catch (e: Exception) {
            lines += "1: Start auf eigenem Display abgelehnt: ${e.javaClass.simpleName}: ${e.message}"
        }
        val startedAt = SystemClock.elapsedRealtime()
        main.postDelayed({
            var drew = false
            if (launched) {
                val img = runCatching { reader.acquireLatestImage() }.getOrNull()
                drew = img != null
                img?.close()
                lines += "1: Bild auf dem eigenen Display nach ${SystemClock.elapsedRealtime() - startedAt} ms: ${if (drew) "ja" else "nein (App lief vermutlich auf dem Hauptbildschirm)"}"
            }
            var touch = false
            if (drew) {
                val r = injectTap(vd!!.display.displayId, w / 2f, h / 2f)
                touch = r.first
                lines += "1: Touch-Weitergabe: ${r.second}"
            }
            runCatching { vd?.release() }
            runCatching { reader.close() }
            if (launched && !drew) {
                // the app may now cover NeoKit on the main screen: come back
                act.startActivity(Intent(act, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            val stage = if (drew && touch) Stage.VIRTUAL_DISPLAY else {
                val (ff, why) = freeformAvailable(act)
                lines += "2: $why"
                if (ff) Stage.FREEFORM else {
                    val overlay = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(act)
                    lines += "3: Rück-Leiste über anderen Apps erlaubt: $overlay"
                    Stage.FALLBACK
                }
            }
            lines += "Gewählt: $stage"
            save(stage, target.pkg, lines)
            done(stage)
        }, 1800)
    }

    /**
     * Touch into another display: needs InputManager.injectInputEvent (hidden) and, for windows of
     * other apps, the INJECT_EVENTS permission. Returns (worked, text).
     */
    fun injectTap(displayId: Int, x: Float, y: Float): Pair<Boolean, String> {
        if (Build.VERSION.SDK_INT < 29) return false to "nicht möglich: MotionEvent kennt vor Android 10 kein Ziel-Display"
        return try {
            val im = Class.forName("android.hardware.input.InputManager")
            val inst = im.getMethod("getInstance").invoke(null)
            val inject = im.getMethod("injectInputEvent", android.view.InputEvent::class.java, Int::class.javaPrimitiveType)
            val setDisplay = MotionEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
            val t = SystemClock.uptimeMillis()
            for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val ev = MotionEvent.obtain(t, SystemClock.uptimeMillis(), action, x, y, 0)
                ev.source = InputDevice.SOURCE_TOUCHSCREEN
                setDisplay.invoke(ev, displayId)
                val ok = inject.invoke(inst, ev, 0) as Boolean
                ev.recycle()
                if (!ok) return false to "injectInputEvent lieferte false"
            }
            true to "ok"
        } catch (e: java.lang.reflect.InvocationTargetException) {
            false to "abgelehnt: ${e.targetException?.javaClass?.simpleName}: ${e.targetException?.message}"
        } catch (e: Throwable) {
            false to "nicht verfügbar: ${e.javaClass.simpleName}: ${e.message}"
        }
    }
}
