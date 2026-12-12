package app.neokit.protocol

/**
 * When to (re)send wifiConnect (1002) while the dongle waits for a phone, and when to reset the
 * dongle instead.
 * Measured (docs/protokoll.md): without 1002 the dongle never scans. After an AA session was dropped
 * (Unplugged, e.g. by an Open with another resolution) every wifiConnect only yields deviceNotFound
 * (1005) after ~0.3 s, also after re-sending the init. Once the host stayed away long enough for the
 * dongle to re-enumerate on USB, the phone was found again within ~3 s.
 * Once (1 of 4 tries) a single 15 s reset was not enough, a 22 s absence then worked; on 12.12. 15:11
 * a 15 s absence was not enough either (deviceNotFound six times), ~29 s were. So the dongle stays
 * alone for 30 s, a second, longer reset follows if the phone is still missing. At most two resets, so a phone that is simply
 * not there causes at most these two and then no more. The resets do not need a seen Unplugged:
 * the dongle also gets stuck in deviceNotFound after a session ended while no host was attached.
 */
class PhoneConnectPolicy(
    private val intervalsMs: LongArray = longArrayOf(1_000, 8_000, 8_000, 15_000, 15_000, 30_000),
    private val afterNotFoundMs: Long = 5_000,
    /** deviceNotFound answers after an Unplugged before the dongle is reset. */
    private val notFoundBeforeReset: Int = 2,
    /** deviceNotFound answers after the first reset before the second one. */
    private val notFoundBeforeSecondReset: Int = 6,
    /**
     * deviceNotFound answers that justify a reset although this app never saw the Unplugged:
     * the dongle drops its session also while no host is attached (seen 12.12. 15:06: after the
     * app went away mid-session the dongle answered deviceNotFound for over 2 minutes).
     */
    private val notFoundWithoutDrop: Int = 6,
    private val holdsMs: LongArray = longArrayOf(30_000, 45_000),
    /** Only reset if the Unplugged was at most this long ago. */
    private val resetWindowMs: Long = 120_000,
) {
    sealed class Action {
        data class Retry(val delayMs: Long) : Action()
        data class ResetDongle(val holdMs: Long) : Action()
    }

    private var n = 0
    private var notFound = 0
    private var unpluggedAtMs = -1L
    private var resets = Int.MAX_VALUE

    /** Delay until the next wifiConnect after entering WaitingForPhone or after a previous attempt. */
    fun next(): Long = intervalsMs[minOf(n, intervalsMs.size - 1)].also { n++ }

    /** Init (Open …) was sent. */
    fun onInit() { notFound = 0; n = 0 }

    /** The phone's AA session ended. */
    fun onUnplugged(nowMs: Long) { unpluggedAtMs = nowMs; resets = 0; notFound = 0 }

    /** The app itself reset the dongle (e.g. new video size): counts as the first reset of a drop. */
    fun onOwnReset(nowMs: Long) { unpluggedAtMs = nowMs; resets = 1; notFound = 0 }

    /** Dongle reported deviceNotFound / connectDeviceFailed. */
    fun onNotFound(nowMs: Long): Action {
        notFound++
        val afterDrop = unpluggedAtMs >= 0 && nowMs - unpluggedAtMs <= resetWindowMs + resets * 60_000L
        if (!afterDrop) {
            // no drop seen in this app: the same two resets at most (resets is untouched = Int.MAX_VALUE)
            val done = if (resets == Int.MAX_VALUE) 0 else resets
            if (done < holdsMs.size && notFound >= notFoundWithoutDrop) {
                resets = done + 1
                return Action.ResetDongle(holdsMs[done])
            }
            return Action.Retry(afterNotFoundMs)
        }
        val need = if (resets == 0) notFoundBeforeReset else notFoundBeforeSecondReset
        if (resets < holdsMs.size && notFound >= need) {
            return Action.ResetDongle(holdsMs[resets++])
        }
        return Action.Retry(afterNotFoundMs)
    }

    /** Phone plugged: start fresh next time. */
    fun reset() { n = 0; notFound = 0 }
}
