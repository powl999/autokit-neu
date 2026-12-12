package app.neokit.protocol

/**
 * "Phone plugged, but no picture" and how to get out of it.
 *
 * Measured (docs/protokoll.md): normally the first video frame comes 1.5–4 s after Plugged. Observed
 * stalls: on the radio three plugs in a row ended without any picture (dongle gave up after 63–90 s and
 * ran into the same stall again); at the PC the phone's Wi-Fi once needed 15 s to join the dongle's
 * 5 GHz network (phone log: "Failed to find network within 7 s"), and three plugs in a row were
 * dropped by the dongle after 5–7 s. Over 2.4 GHz the phone joined within 1 s.
 *
 * A stall is: no picture [stallMs] after Plugged, one plug without picture that lasted at least
 * [failedPlugMs], or [quickFailedPlugs] shorter plugs without picture in a row.
 *
 * The first stall restarts the dongle on the other band (5 -> 2.4 GHz; with 2.4 GHz set in the app
 * nothing is switched, 5 GHz is never forced). Later stalls only reset the dongle: then the band is
 * not the problem, and switching back and forth would only cost time.
 */
class StallPolicy(
    /** No picture this long after Plugged while the phone is still plugged = stalled. */
    val stallMs: Long = 30_000,
    /** A plug the dongle ended itself (Unplugged) counts on its own only if it lasted this long. */
    val failedPlugMs: Long = 10_000,
    /** Shorter plugs without a picture count only this many in a row. */
    val quickFailedPlugs: Int = 3,
) {
    sealed class Decision {
        /** Start the next session with command 24 (2.4 GHz) instead of 25. */
        object Use24g : Decision()
        /** Keep the band, only reset the dongle. */
        object Reset : Decision()
    }

    /** The next start uses 2.4 GHz (app setting or earlier switch). */
    var use24g = false
        private set
    private var plugAtMs = -1L
    private var plugHadVideo = false
    private var quickFails = 0

    /** Service starts: [setting24g] = 2.4 GHz chosen or remembered in the app. */
    fun start(setting24g: Boolean) {
        use24g = setting24g
        plugAtMs = -1L
        quickFails = 0
    }

    fun onPlugged(nowMs: Long) {
        plugAtMs = nowMs
        plugHadVideo = false
    }

    fun onVideo() {
        plugHadVideo = true
        quickFails = 0
    }

    /** True if the plug that just ended means "stalled" (StallPolicy). */
    fun onUnplugged(nowMs: Long): Boolean {
        if (plugAtMs < 0 || plugHadVideo) return false
        if (nowMs - plugAtMs >= failedPlugMs) return true
        return ++quickFails >= quickFailedPlugs
    }

    fun stalled(): Decision = if (use24g) Decision.Reset else { use24g = true; Decision.Use24g }
}
