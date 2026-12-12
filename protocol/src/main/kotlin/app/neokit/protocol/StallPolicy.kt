package app.neokit.protocol

/**
 * "Phone plugged, but no picture" and when to react to it.
 *
 * Measured (docs/protokoll.md): normally the first video frame comes 1.5–4 s after Plugged. Observed
 * stalls: on the radio three plugs in a row ended without any picture (dongle gave up after 63–90 s and
 * ran into the same stall again); at the PC the phone's Wi-Fi once needed 15 s to join the dongle's
 * network, and four plugs in a row were dropped by the dongle after 5–21 s.
 *
 * A stall is: no picture [stallMs] after Plugged, one plug without picture that lasted at least
 * [failedPlugMs], or [quickFailedPlugs] shorter plugs without picture in a row. The app then resets
 * the dongle (the remedy that is confirmed for a dongle that cannot find its phone). The Wi-Fi band
 * is never changed automatically: the dongle always gets the band chosen in the app.
 */
class StallPolicy(
    /** No picture this long after Plugged while the phone is still plugged = stalled. */
    val stallMs: Long = 30_000,
    /** A plug the dongle ended itself (Unplugged) counts on its own only if it lasted this long. */
    val failedPlugMs: Long = 10_000,
    /** Shorter plugs without a picture count only this many in a row. */
    val quickFailedPlugs: Int = 3,
) {
    private var plugAtMs = -1L
    private var plugHadVideo = false
    private var quickFails = 0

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
}
