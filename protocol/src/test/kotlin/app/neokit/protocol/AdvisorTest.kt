package app.neokit.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DisplayAdvisorTest {
    @Test
    fun typicalRadio1024x600UsesProvenSize() {
        val s = DisplayAdvisor.suggest(DisplayFacts(1024, 600, 160))
        assertEquals(1280 to 720, s.best.width to s.best.height)
        // 1024 px shows 1280 px video at 0.8 -> dpi raised to keep the radio's UI size
        assertEquals(200, s.best.dpi)
        assertTrue(s.notes.any { it.code == "threshold_unknown" })
        assertTrue(s.alternatives.any { it.note == "exact" && it.width == 1024 && it.height == 600 })
    }

    @Test
    fun weakDeviceCapsFpsAndSize() {
        val s = DisplayAdvisor.suggest(DisplayFacts(1920, 720, 160, weakDevice = true))
        assertEquals(1280, s.best.width)
        assertEquals(25, s.best.fps)
        assertTrue(s.alternatives.none { it.width > 1280 })
        assertTrue(s.notes.any { it.code == "weak_cap" })
    }

    @Test
    fun smallDecoderFallsBackTo800x480() {
        val s = DisplayAdvisor.suggest(DisplayFacts(1280, 720, 160, decoderMaxW = 1024, decoderMaxH = 768))
        assertEquals(800 to 480, s.best.width to s.best.height)
    }

    @Test
    fun portraitAndInsets() {
        val s = DisplayAdvisor.suggest(DisplayFacts(800, 1280, 213, insetTop = 40, insetBottom = 0))
        assertTrue(s.notes.any { it.code == "portrait" })
        assertEquals(40, s.best.marginTop)
        // exact fit uses the usable area (1280 x 760)
        assertTrue(s.alternatives.any { it.note == "exact" && it.width == 1280 && it.height == 760 })
    }

    @Test
    fun wideThresholdLowersDpi() {
        LayoutRules.wideMinWidthDp = 1066
        try {
            val s = DisplayAdvisor.suggest(DisplayFacts(1024, 600, 160))
            assertEquals(1280 * 160 / 1066, s.best.dpi)
            assertTrue(s.notes.any { it.code == "dpi_lowered" })
        } finally {
            LayoutRules.wideMinWidthDp = null
        }
    }
}

class PhoneConnectPolicyTest {
    @Test
    fun intervalsGrowAndStayAtLast() {
        val p = PhoneConnectPolicy()
        val seq = List(8) { p.next() }
        assertEquals(listOf(1_000L, 8_000, 8_000, 15_000, 15_000, 30_000, 30_000, 30_000), seq)
        p.reset()
        assertEquals(1_000L, p.next())
    }

    @Test
    fun resetOnlyOncePerUnplugged() {
        val p = PhoneConnectPolicy()
        p.onInit()
        // phone simply absent: never reset
        repeat(5) { assertEquals(PhoneConnectPolicy.Action.Retry(5_000), p.onNotFound(it * 5_000L)) }
        p.onUnplugged(100_000)
        assertEquals(PhoneConnectPolicy.Action.Retry(5_000), p.onNotFound(101_000))
        assertEquals(PhoneConnectPolicy.Action.ResetDongle, p.onNotFound(106_000))
        p.onInit()
        repeat(5) { assertEquals(PhoneConnectPolicy.Action.Retry(5_000), p.onNotFound(130_000L + it * 5_000)) }
    }

    @Test
    fun noResetLongAfterUnplugged() {
        val p = PhoneConnectPolicy()
        p.onUnplugged(0)
        assertEquals(PhoneConnectPolicy.Action.Retry(5_000), p.onNotFound(200_000))
        assertEquals(PhoneConnectPolicy.Action.Retry(5_000), p.onNotFound(205_000))
    }
}
