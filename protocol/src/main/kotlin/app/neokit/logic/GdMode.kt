package app.neokit.logic

/**
 * Which picture the radio shows: GlassDrive (the phone streams its own UI) or Android Auto through
 * the dongle. Pure logic, unit-tested here — the two services must never run at the same time: both
 * would pull the phone's Wi-Fi radio in different directions (docs/transport.md, "Moduswechsel").
 */
object GdMode {
    const val AA = "aa"
    const val GLASSDRIVE = "glassdrive"

    /** Unknown or empty stored value falls back to Android Auto (the app's original job). */
    fun normalise(v: String?): String = if (v == GLASSDRIVE) GLASSDRIVE else AA

    /** The other mode. */
    fun other(v: String?): String = if (normalise(v) == GLASSDRIVE) AA else GLASSDRIVE

    /** True when the phone's GlassDrive receiver should run. */
    fun glassdrive(v: String?) = normalise(v) == GLASSDRIVE

    /** True when the dongle link should run. */
    fun dongle(v: String?) = !glassdrive(v)
}

/**
 * What happens when the radio starts up (ignition, boot broadcast, or the app being opened).
 * Exactly one side may be started; the other is stopped so it cannot grab the phone's Wi-Fi.
 */
data class ModePlan(val start: String?, val stop: String?) {
    companion object {
        /** Nothing to do: the wanted service already runs and the other one does not. */
        val IDLE = ModePlan(null, null)

        fun of(mode: String?, gdRunning: Boolean, linkRunning: Boolean): ModePlan {
            val wantGd = GdMode.glassdrive(mode)
            return when {
                // GlassDrive wanted and running: keep the dongle away (it would take the phone's WLAN).
                wantGd && gdRunning && !linkRunning -> IDLE
                wantGd && !gdRunning && linkRunning -> ModePlan("glassdrive", "link")
                wantGd && !gdRunning && !linkRunning -> ModePlan("glassdrive", null)
                // Android Auto wanted: the GlassDrive receiver must be off; a running dongle link stays.
                else -> when {
                    gdRunning -> ModePlan(null, "glassdrive")
                    linkRunning -> IDLE
                    else -> IDLE
                }
            }
        }
    }
}
