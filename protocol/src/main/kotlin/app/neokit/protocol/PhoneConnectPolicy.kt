package app.neokit.protocol

/**
 * When to (re)send wifiConnect (1002) while the dongle waits for a phone.
 * Measured: without 1002 the dongle never starts scanning; after a dropped AA session it answers
 * deviceNotFound (1005) and stays idle until asked again (docs/protokoll.md 6.3).
 */
class PhoneConnectPolicy(
    private val intervalsMs: LongArray = longArrayOf(1_000, 8_000, 8_000, 15_000, 15_000, 30_000),
    private val afterNotFoundMs: Long = 5_000,
) {
    private var n = 0

    /** Delay until the next wifiConnect after entering WaitingForPhone or after a previous attempt. */
    fun next(): Long = intervalsMs[minOf(n, intervalsMs.size - 1)].also { n++ }

    /** Dongle reported deviceNotFound / connectDeviceFailed. */
    fun onNotFound(): Long = afterNotFoundMs

    fun reset() { n = 0 }
}
