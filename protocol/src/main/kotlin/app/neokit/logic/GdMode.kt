package app.neokit.logic

/**
 * Which picture the radio shows: GlassDrive (the phone streams its own UI) or Android Auto through
 * the dongle. Pure logic, unit-tested here — the two services must never run at the same time: both
 * would pull the phone's Wi-Fi radio in different directions (docs/transport.md, "Moduswechsel").
 */
object GdMode {
    const val AA = "aa"
    const val CARPLAY = "carplay"
    const val GLASSDRIVE = "glassdrive"
    /** Both receivers wait; the first phone that brings a picture wins this drive (see [ModePlan]). */
    const val AUTO = "auto"

    /** Side that won in [AUTO]. */
    const val WIN_GD = "glassdrive"
    const val WIN_LINK = "link"

    val ALL = listOf(AUTO, AA, CARPLAY, GLASSDRIVE)

    /** Unknown or empty stored value falls back to Android Auto (the app's original job). */
    fun normalise(v: String?): String = if (v != null && v in ALL) v else AA

    /** The other mode. */
    fun other(v: String?): String = if (normalise(v) == GLASSDRIVE) AA else GLASSDRIVE

    /** True when the picture is the phone's GlassDrive stream (page 0 = GlassDrive page). */
    fun glassdrive(v: String?, winner: String? = null) = normalise(v).let { it == GLASSDRIVE || (it == AUTO && winner == WIN_GD) }

    /** True when the dongle link may run. */
    fun dongle(v: String?, winner: String? = null) = normalise(v).let { it == AA || it == CARPLAY || (it == AUTO && winner != WIN_GD) }

    /** True when the GlassDrive receiver may run. */
    fun receiver(v: String?, winner: String? = null) = normalise(v).let { it == GLASSDRIVE || (it == AUTO && winner != WIN_LINK) }

    /** Dongle phone setting: CarPlay needs the iPhone handling, everything else is Android Auto. */
    fun phoneKind(v: String?) = if (normalise(v) == CARPLAY) "carplay" else "auto"

    /** Switch value for the stored mode + the older separate phone-kind setting. */
    fun shown(mode: String?, phoneKind: String?) = normalise(mode).let { if (it == AA && phoneKind == "carplay") CARPLAY else it }
}

/**
 * What happens when the radio starts up (ignition, boot broadcast, or the app being opened).
 * Exactly one side may be started; the other is stopped so it cannot grab the phone's Wi-Fi.
 */
data class ModePlan(val start: String?, val stop: String?) {
    companion object {
        /** Nothing to do: the wanted service already runs and the other one does not. */
        val IDLE = ModePlan(null, null)

        fun of(mode: String?, gdRunning: Boolean, linkRunning: Boolean, winner: String? = null): ModePlan {
            if (GdMode.normalise(mode) == GdMode.AUTO) {
                if (winner == GdMode.WIN_GD) return of(GdMode.GLASSDRIVE, gdRunning, linkRunning)
                if (winner == GdMode.WIN_LINK) return of(GdMode.AA, gdRunning, linkRunning)
                // nobody won yet: both wait, the phone picks (GlassDrive app or wireless AA/CarPlay)
                return when {
                    !gdRunning && !linkRunning -> ModePlan("both", null)
                    !gdRunning -> ModePlan("glassdrive", null)
                    !linkRunning -> ModePlan("link", null)
                    else -> IDLE
                }
            }
            val wantGd = GdMode.glassdrive(mode)
            return when {
                // GlassDrive wanted and running: keep the dongle away (it would take the phone's WLAN).
                wantGd && gdRunning && !linkRunning -> IDLE
                wantGd && gdRunning && linkRunning -> ModePlan(null, "link")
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
