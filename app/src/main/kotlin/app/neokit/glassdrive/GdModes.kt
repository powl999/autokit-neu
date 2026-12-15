package app.neokit.glassdrive

import android.content.Context
import app.neokit.core.AppLog
import app.neokit.link.LinkService
import app.neokit.logic.GdMode
import app.neokit.logic.ModePlan

/**
 * The one place that decides which picture runs: GlassDrive (phone streams its own UI) or Android
 * Auto through the dongle. Both must never run at once — each pulls the phone's Wi-Fi radio in a
 * different direction and the chip then switches channels constantly (docs/transport.md).
 *
 * Every caller goes through here; [GdMode]/[ModePlan] hold the decision as tested pure logic.
 */
object GdModes {

    /** Current mode from the settings, normalised. */
    fun current(ctx: Context): String = GdMode.normalise((ctx.applicationContext as app.neokit.NeoKitApp).settings.gdMode)

    /** True when GlassDrive is the wanted picture. */
    fun glassdrive(ctx: Context) = GdMode.glassdrive(current(ctx))

    /**
     * Bring the radio into [mode]: start what is wanted, stop whatever else runs. Returns a short
     * line for the log/diagnostics ("nothing to do", "GlassDrive started", …).
     */
    fun apply(ctx: Context, mode: String): String {
        val m = GdMode.normalise(mode)
        val s = (ctx.applicationContext as app.neokit.NeoKitApp).settings
        val was = s.gdMode
        s.gdMode = m
        val plan = ModePlan.of(m, GdService.instance != null, LinkService.instance != null)
        AppLog.i("gd", "mode $was -> $m: start=${plan.start ?: "–"} stop=${plan.stop ?: "–"}")
        when (plan.stop) {
            "link" -> LinkService.stop(ctx)
            "glassdrive" -> GdService.stop(ctx)
            null -> {}
        }
        return when (plan.start) {
            "glassdrive" -> { GdService.openPage(ctx); "GlassDrive gestartet" }
            "link" -> { LinkService.start(ctx, "mode aa"); "Android Auto gestartet" }
            else -> "nichts zu tun"
        }
    }

    /** Flip to the other mode (the menu button on the GlassDrive page). */
    fun toggle(ctx: Context): String = apply(ctx, GdMode.other(current(ctx)))
}
