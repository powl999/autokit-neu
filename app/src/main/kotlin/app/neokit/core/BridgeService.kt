package app.neokit.core

/** Phone bridge receiver (Phase 11); filled in by the bridge service. */
object BridgeService {
    @Volatile var connected = false
    fun statusText() = "aus"
}
