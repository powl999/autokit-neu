package app.neokit.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import app.neokit.R
import app.neokit.core.AppLog

/**
 * "Modify system settings" (WRITE_SETTINGS). Radio ROMs tie the volume to it: without it the volume
 * slider on the "Klang" page does nothing. Asked once per app start, with a short explanation.
 */
object SystemWrite {
    private var askedThisRun = false

    fun granted(ctx: Context) = Build.VERSION.SDK_INT < 23 || Settings.System.canWrite(ctx)

    /** Explains and opens the system page for this app; at most once per app start unless [force]. */
    fun request(act: Activity, force: Boolean = false) {
        if (granted(act) || (askedThisRun && !force) || act.isFinishing) return
        askedThisRun = true
        AlertDialog.Builder(act).setTitle(R.string.write_settings_title).setMessage(R.string.write_settings_text)
            .setPositiveButton(R.string.write_settings_open) { _, _ -> open(act) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    fun open(act: Activity) {
        AppLog.i("ui", "asking for WRITE_SETTINGS")
        runCatching {
            act.startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${act.packageName}")))
        }.onFailure { runCatching { act.startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS)) } }
    }
}
