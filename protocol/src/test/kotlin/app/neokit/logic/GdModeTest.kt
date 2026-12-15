package app.neokit.logic

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.Test

/** Mode switch: GlassDrive and the dongle link are never on at the same time. */
class GdModeTest {
    @Test
    fun unknownValueFallsBackToAa() {
        assertEquals(GdMode.AA, GdMode.normalise(null))
        assertEquals(GdMode.AA, GdMode.normalise(""))
        assertEquals(GdMode.AA, GdMode.normalise("glass"))
        assertEquals(GdMode.GLASSDRIVE, GdMode.normalise(GdMode.GLASSDRIVE))
    }

    @Test
    fun otherFlips() {
        assertEquals(GdMode.GLASSDRIVE, GdMode.other(GdMode.AA))
        assertEquals(GdMode.AA, GdMode.other(GdMode.GLASSDRIVE))
        assertEquals(GdMode.GLASSDRIVE, GdMode.other(null))
    }

    @Test
    fun exactlyOneSideRuns() {
        assertTrue(GdMode.dongle(GdMode.AA)); assertFalse(GdMode.glassdrive(GdMode.AA))
        assertTrue(GdMode.glassdrive(GdMode.GLASSDRIVE)); assertFalse(GdMode.dongle(GdMode.GLASSDRIVE))
    }

    @Test
    fun glassDriveWantedAndRunningStaysQuiet() {
        val p = ModePlan.of(GdMode.GLASSDRIVE, gdRunning = true, linkRunning = false)
        assertEquals(ModePlan.IDLE, p)
    }

    @Test
    fun glassDriveWantedButLinkStillRunsStopsTheLink() {
        val p = ModePlan.of(GdMode.GLASSDRIVE, gdRunning = false, linkRunning = true)
        assertEquals(ModePlan("glassdrive", "link"), p)
    }

    @Test
    fun glassDriveWantedAndNothingRunsStartsIt() {
        assertEquals(ModePlan("glassdrive", null), ModePlan.of(GdMode.GLASSDRIVE, false, false))
    }

    @Test
    fun aaWantedStopsTheGlassDriveReceiver() {
        val p = ModePlan.of(GdMode.AA, gdRunning = true, linkRunning = false)
        assertEquals(ModePlan(null, "glassdrive"), p)
    }

    @Test
    fun aaWantedAndBothRunKeepsTheLink() {
        // the receiver is stopped, the dongle keeps going (it already owns the phone's WLAN)
        val p = ModePlan.of(GdMode.AA, gdRunning = true, linkRunning = true)
        assertEquals(ModePlan(null, "glassdrive"), p)
    }

    @Test
    fun aaWantedAndNothingRunsStaysQuiet() {
        assertEquals(ModePlan.IDLE, ModePlan.of(GdMode.AA, false, false))
    }

    @Test
    fun everyCombinationStartsAtMostOneSide() {
        for (mode in listOf(null, "", GdMode.AA, GdMode.GLASSDRIVE)) {
            for (gd in listOf(false, true)) {
                for (link in listOf(false, true)) {
                    val p = ModePlan.of(mode, gd, link)
                    val started = listOfNotNull(p.start).size
                    assertTrue(started <= 1, "$mode gd=$gd link=$link -> $p")
                    assertEquals(null, p.stop?.let { if (it == p.start) "both" else null })
                }
            }
        }
    }
}
