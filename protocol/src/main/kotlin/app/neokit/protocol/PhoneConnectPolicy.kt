package app.neokit.protocol

/**
 * When to (re)send wifiConnect (1002) while the dongle waits for a phone, and when to reset the
 * dongle instead.
 * Measured (docs/protokoll.md): without 1002 the dongle never scans. After an AA session was dropped
 * (Unplugged, e.g. by an Open with another resolution) every wifiConnect only yields deviceNotFound
 * (1005) after ~0.3 s, also after re-sending the init. Once the host stayed away long enough for the
 * dongle to re-enumerate on USB, the phone was found again within ~3 s.
 * A reset is done at most once per Unplugged, so a phone that is simply not there never causes a
 * reset loop.
 */
class PhoneConnectPolicy(
    private val intervalsMs: LongArray = longArrayOf(1_000, 8_000, 8_000, 15_000, 15_000, 30_000),
    private val afterNotFoundMs: Long = 5_000,
    /** deviceNotFound answers after an Unplugged before the dongle is reset. */
    private val notFoundBeforeReset: Int = 2,
    /** Only reset if the Unplugged was at most this long ago. */
    private val resetWindowMs: Long = 120_000,
) {
    sealed class Action {
        data class Retry(val delayMs: Long) : Action()
        object ResetDongle : Action()
    }

    private var n = 0
    private var notFound = 0
    private var unpluggedAtMs = -1L
    private var resetDone = true

    /** Delay until the next wifiConnect after entering WaitingForPhone or after a previous attempt. */
    fun next(): Long = intervalsMs[minOf(n, intervalsMs.size - 1)].also { n++ }

    /** Init (Open …) was sent. */
    fun onInit() { notFound = 0; n = 0 }

    /** The phone's AA session ended. */
    fun onUnplugged(nowMs: Long) { unpluggedAtMs = nowMs; resetDone = false; notFound = 0 }

    /** Dongle reported deviceNotFound / connectDeviceFailed. */
    fun onNotFound(nowMs: Long): Action {
        notFound++
        if (!resetDone && unpluggedAtMs >= 0 && notFound >= notFoundBeforeReset && nowMs - unpluggedAtMs <= resetWindowMs) {
            resetDone = true
            return Action.ResetDongle
        }
        return Action.Retry(afterNotFoundMs)
    }

    /** Phone plugged: start fresh next time. */
    fun reset() { n = 0; notFound = 0 }
}
