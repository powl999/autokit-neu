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

    @Test
    fun autoStartsBothUntilOneWins() {
        assertEquals(ModePlan("both", null), ModePlan.of(GdMode.AUTO, false, false))
        assertEquals(ModePlan("link", null), ModePlan.of(GdMode.AUTO, true, false))
        assertEquals(ModePlan.IDLE, ModePlan.of(GdMode.AUTO, true, true))
        assertTrue(GdMode.receiver(GdMode.AUTO) && GdMode.dongle(GdMode.AUTO))
        assertFalse(GdMode.glassdrive(GdMode.AUTO))
    }

    @Test
    fun autoWinnerStopsTheOther() {
        assertEquals("link", ModePlan.of(GdMode.AUTO, true, true, GdMode.WIN_GD).stop)
        assertEquals(ModePlan(null, "glassdrive"), ModePlan.of(GdMode.AUTO, true, true, GdMode.WIN_LINK))
        assertTrue(GdMode.glassdrive(GdMode.AUTO, GdMode.WIN_GD))
        assertFalse(GdMode.dongle(GdMode.AUTO, GdMode.WIN_GD))
        assertFalse(GdMode.receiver(GdMode.AUTO, GdMode.WIN_LINK))
    }

    @Test
    fun carPlayIsADongleMode() {
        assertTrue(GdMode.dongle(GdMode.CARPLAY)); assertFalse(GdMode.receiver(GdMode.CARPLAY))
        assertEquals("carplay", GdMode.phoneKind(GdMode.CARPLAY))
        assertEquals("auto", GdMode.phoneKind(GdMode.AUTO))
        assertEquals(GdMode.CARPLAY, GdMode.shown(GdMode.AA, "carplay"))
        assertEquals(GdMode.GLASSDRIVE, GdMode.shown(GdMode.GLASSDRIVE, "carplay"))
    }
}
