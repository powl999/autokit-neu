package app.neokit.core

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import java.util.Locale

/** The radio's other apps, for the launcher pages. */
object AppCatalog {
    class App(val pkg: String, val cls: String, val label: String) {
        override fun toString() = label
    }

    private var icons = HashMap<String, Drawable>()
    private var cache: List<App>? = null
    private var cacheFor: String? = null

    /** Apps with a launcher icon, alphabetically, without NeoKit itself. */
    fun launchable(ctx: Context): List<App> {
        val pm = ctx.packageManager
        val list = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .filter { it.activityInfo.packageName != ctx.packageName && it.activityInfo.exported }
            .map { App(it.activityInfo.packageName, it.activityInfo.name, it.loadLabel(pm).toString()) }
            .distinctBy { it.pkg }
            .sortedBy { it.label.lowercase(Locale.getDefault()) }
        cache = list
        cacheFor = ctx.packageName
        return list
    }

    fun find(ctx: Context, pkg: String): App? = launchable(ctx).firstOrNull { it.pkg == pkg }

    /** Icon on first use (kept; launcher pages are rebuilt on day/night switches). */
    fun icon(ctx: Context, a: App): Drawable? {
        if (!icons.containsKey(a.pkg)) runCatching {
            val launch = ctx.packageManager.getLaunchIntentForPackage(a.pkg) ?: return null
            val cmp = launch.component ?: return null
            icons[a.pkg] = ctx.packageManager.getActivityInfo(cmp, 0).loadIcon(ctx.packageManager)
        }
        return icons[a.pkg]
    }

    /** Starts the app's launcher activity; false if the radio refuses. */
    fun open(ctx: Context, a: App): Boolean = try {
        val i = ctx.packageManager.getLaunchIntentForPackage(a.pkg)
            ?: Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(a.pkg, a.cls)
        ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: Exception) {
        AppLog.w("launcher", "cannot start ${a.pkg}", e)
        false
    }

    /**
     * The radio's DSP / sound settings app. These units ship with a fixed system app for it (e.g.
     * `com.tw.eq` on MT8163 radios, `com.ts.set.dsp` on Junsun); its settings live in the car's
     * MCU, so NeoKit can only open it, not embed it.
     */
    fun dsp(ctx: Context, chosen: String): App? {
        val all = launchable(ctx)
        if (chosen.isNotEmpty()) all.firstOrNull { it.pkg == chosen }?.let { return it }
        for (pkg in listOf("com.tw.eq", "com.ts.set.dsp", "com.android.dsp")) all.firstOrNull { it.pkg == pkg }?.let { return it }
        return all.firstOrNull { looksLikeDsp(it) }
    }

    /** Apps that could be the DSP app: chosen first, then by name. */
    fun dspCandidates(ctx: Context, chosen: String): List<App> {
        val all = launchable(ctx)
        return all.sortedWith(compareByDescending<App> { it.pkg == chosen }.thenByDescending { looksLikeDsp(it) })
    }

    private fun looksLikeDsp(a: App): Boolean {
        val l = a.label.lowercase(Locale.ROOT)
        val p = a.pkg.lowercase(Locale.ROOT)
        return l == "dsp" || l == "eq" || l.contains("dsp") || l.contains("equalizer") || l.contains("klang") ||
            p.contains(".dsp") || p.endsWith(".eq")
    }
}
