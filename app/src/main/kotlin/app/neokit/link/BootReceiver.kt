package app.neokit.link

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings as SysSettings
import app.neokit.NeoKitApp
import app.neokit.core.AppLog
import app.neokit.glassdrive.GdModes
import app.neokit.ui.MainActivity

/**
 * Autostart: start the link service on boot (and after app updates). The screen itself can only be
 * opened from the background with "display over other apps" granted, or when NeoKit is the home app.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val app = ctx.applicationContext as NeoKitApp
        AppLog.i("boot", "received ${intent.action}")
        if (!app.settings.autostart) return
        // One picture only: in GlassDrive mode the dongle stays away (GdModes decides, see docs/transport.md).
        val r = GdModes.apply(ctx, app.settings.gdMode)
        AppLog.i("boot", "mode applied: $r")
        val canOpen = Build.VERSION.SDK_INT < 29 || SysSettings.canDrawOverlays(ctx)
        if (canOpen && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            try {
                ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) {
                AppLog.w("boot", "could not open the screen", e)
            }
        }
    }
}
