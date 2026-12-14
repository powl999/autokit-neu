package app.neokit.core

import android.content.Context
import android.content.Intent
import android.provider.Settings as SysSettings

/**
 * The radio's own phone-projection app (ZLink, licensed by the radio maker) for use without the
 * dongle. NeoKit only starts it; it cannot reuse ZLink's licence or certificates.
 */
object DirectLink {
    class App(val pkg: String, val label: String)

    /** Chosen app, else the first launchable app whose name contains "zlink". */
    fun find(ctx: Context, settings: Settings): App? {
        val pm = ctx.packageManager
        val all = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val apps = all.map { App(it.activityInfo.packageName, it.loadLabel(pm).toString()) }.distinctBy { it.pkg }
        if (settings.zlinkPkg.isNotEmpty()) apps.firstOrNull { it.pkg == settings.zlinkPkg }?.let { return it }
        return apps.firstOrNull { Regex("z-?link", RegexOption.IGNORE_CASE).containsMatchIn(it.label) || it.pkg.contains("zlink", true) }
    }

    fun open(ctx: Context, app: App): Boolean {
        val i = ctx.packageManager.getLaunchIntentForPackage(app.pkg) ?: return false
        return runCatching { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); AppLog.i("link", "Direktverbindung: ${app.label} gestartet"); true }.getOrDefault(false)
    }

    private var noDongleSince = 0L

    /**
     * Called with each state update. In "auto" mode opens ZLink once per boot when no dongle was
     * seen for 10 s.
     */
    fun onNoDongle(ctx: Context, settings: Settings, noDongle: Boolean) {
        if (!noDongle) { noDongleSince = 0; return }
        val t = System.currentTimeMillis()
        if (noDongleSince == 0L) noDongleSince = t
        if (settings.zlinkMode != "auto" || t - noDongleSince < 10_000) return
        val boot = SysSettings.Global.getInt(ctx.contentResolver, SysSettings.Global.BOOT_COUNT, -1)
        val p = ctx.getSharedPreferences("directlink", Context.MODE_PRIVATE)
        if (p.getInt("boot", -2) == boot) return
        val app = find(ctx, settings) ?: return
        p.edit().putInt("boot", boot).apply()
        open(ctx, app)
    }

}
