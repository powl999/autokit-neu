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

    /** Automatik: which side brought the first picture this drive (null = both still wait). */
    @Volatile var winner: String? = null; private set

    /** True when GlassDrive is the picture (page 0 = the phone's stream). */
    fun glassdrive(ctx: Context) = GdMode.glassdrive(current(ctx), winner)

    /** True when the dongle link may run now. */
    fun dongle(ctx: Context) = GdMode.dongle(current(ctx), winner)

    /** True when the GlassDrive receiver may run now. */
    fun receiver(ctx: Context) = GdMode.receiver(current(ctx), winner)

    fun isAuto(ctx: Context) = current(ctx) == GdMode.AUTO

    /**
     * Automatik: [side] (GdMode.WIN_GD / WIN_LINK) brought a picture first, the other one is stopped
     * for this drive so it cannot pull the phone's Wi-Fi away.
     */
    fun won(ctx: Context, side: String) {
        if (!isAuto(ctx) || winner == side) return
        winner = side
        AppLog.i("gd", "auto: $side won")
        apply(ctx, GdMode.AUTO)
        if (side == GdMode.WIN_GD) GdService.openPage(ctx)
    }

    /** Automatik: the winner's phone is gone: both wait again. */
    fun lost(ctx: Context, side: String) {
        if (!isAuto(ctx) || winner != side) return
        winner = null
        AppLog.i("gd", "auto: $side lost, both wait again")
        apply(ctx, GdMode.AUTO)
    }

    /**
     * Bring the radio into [mode]: start what is wanted, stop whatever else runs. Returns a short
     * line for the log/diagnostics ("nothing to do", "GlassDrive started", …).
     */
    fun apply(ctx: Context, mode: String): String {
        val m = GdMode.normalise(mode)
        val s = (ctx.applicationContext as app.neokit.NeoKitApp).settings
        val was = s.gdMode
        if (m != GdMode.AUTO) winner = null
        // switching to Automatik while a phone already shows its picture: that side has won already
        if (m == GdMode.AUTO && winner == null) winner = when {
            GdService.instance?.state == GdService.State.STREAMING -> GdMode.WIN_GD
            app.neokit.link.DongleState.phoneType != 0 -> GdMode.WIN_LINK
            else -> null
        }
        s.gdMode = m
        // the dongle side needs to know AA vs CarPlay; a running link restarts with the new kind
        val kind = GdMode.phoneKind(m)
        val kindChanged = s.phoneKind != kind
        s.phoneKind = kind
        val plan = ModePlan.of(m, GdService.instance != null, LinkService.instance != null, winner)
        AppLog.i("gd", "mode $was -> $m (winner ${winner ?: "–"}): start=${plan.start ?: "–"} stop=${plan.stop ?: "–"}")
        when (plan.stop) {
            "link" -> LinkService.stop(ctx)
            "glassdrive" -> GdService.stop(ctx)
            null -> {}
        }
        if (kindChanged && plan.stop != "link" && LinkService.instance != null) {
            LinkService.stop(ctx); LinkService.start(ctx, "phone kind $kind")
        }
        return when (plan.start) {
            "glassdrive" -> { if (m == GdMode.AUTO) GdService.start(ctx) else GdService.openPage(ctx); "GlassDrive gestartet" }
            "link" -> { LinkService.start(ctx, "mode $m"); "Android Auto/CarPlay gestartet" }
            "both" -> { GdService.start(ctx); LinkService.start(ctx, "mode auto"); "Automatik: beide warten" }
            else -> "nichts zu tun"
        }
    }

    /** Flip to the other mode (the menu button on the GlassDrive page). */
    fun toggle(ctx: Context): String = apply(ctx, GdMode.other(current(ctx)))
}
