package app.neokit.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DisplayAdvisorTest {
    @Test
    fun frameForMatchesMeasurements() {
        assertEquals(800 to 480, LayoutRules.frameFor(800, 480))
        assertEquals(1280 to 720, LayoutRules.frameFor(1024, 600))
        assertEquals(1280 to 720, LayoutRules.frameFor(1280, 720))
        assertEquals(1920 to 1080, LayoutRules.frameFor(1280, 800))
        assertEquals(1920 to 1080, LayoutRules.frameFor(1920, 720))
        assertEquals(null, LayoutRules.frameFor(2560, 1080))
    }

    @Test
    fun typicalRadio1024x600IsExact() {
        val s = DisplayAdvisor.suggest(DisplayFacts(1024, 600, 160))
        assertEquals(1024 to 600, s.best.width to s.best.height)
        assertEquals(160, s.best.dpi)
        assertTrue(s.notes.any { it.code == "frame_size" && it.args.take(2) == listOf(1280, 720) })
    }

    @Test
    fun weakDeviceShrinksToFit720pFrame() {
        val s = DisplayAdvisor.suggest(DisplayFacts(1920, 720, 160, weakDevice = true))
        assertEquals(1280 to 480, s.best.width to s.best.height)
        assertEquals(106, s.best.dpi)
        assertEquals(25, s.best.fps)
        assertTrue(s.alternatives.none { it.width > 1280 })
        assertTrue(s.notes.any { it.code == "weak_cap" } && s.notes.any { it.code == "scaled" })
    }

    @Test
    fun smallDecoderFallsBackTo800x480Frame() {
        val s = DisplayAdvisor.suggest(DisplayFacts(1280, 720, 160, decoderMaxW = 1024, decoderMaxH = 768))
        assertEquals(800 to 450, s.best.width to s.best.height)
    }

    @Test
    fun portraitAndInsets() {
        val s = DisplayAdvisor.suggest(DisplayFacts(800, 1280, 213, insetTop = 40, insetBottom = 0))
        assertTrue(s.notes.any { it.code == "portrait" })
        assertEquals(40, s.best.marginTop)
        assertEquals(1280 to 760, s.best.width to s.best.height)
    }

    @Test
    fun wideThresholdLowersDpi() {
        LayoutRules.wideMinWidthDp = 1066
        try {
            val s = DisplayAdvisor.suggest(DisplayFacts(1024, 600, 160))
            assertEquals(1024 * 160 / 1066, s.best.dpi)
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
    fun atMostTwoResetsPerUnplugged() {
        val p = PhoneConnectPolicy()
        p.onInit()
        // phone simply absent: at most the two resets, then never again
        repeat(5) { assertEquals(PhoneConnectPolicy.Action.Retry(5_000), p.onNotFound(it * 5_000L)) }
        assertEquals(PhoneConnectPolicy.Action.ResetDongle(30_000), p.onNotFound(25_000))
        p.onInit()
        repeat(5) { assertEquals(PhoneConnectPolicy.Action.Retry(5_000), p.onNotFound(50_000L + it * 5_000L)) }
        assertEquals(PhoneConnectPolicy.Action.ResetDongle(45_000), p.onNotFound(75_000))
        p.onInit()
        repeat(20) { assertEquals(PhoneConnectPolicy.Action.Retry(5_000), p.onNotFound(120_000L + it * 5_000L)) }

        val r = PhoneConnectPolicy()
        r.onUnplugged(100_000)
        assertEquals(PhoneConnectPolicy.Action.Retry(5_000), r.onNotFound(101_000))
        assertEquals(PhoneConnectPolicy.Action.ResetDongle(30_000), r.onNotFound(106_000))
        r.onInit()
        repeat(5) { assertEquals(PhoneConnectPolicy.Action.Retry(5_000), r.onNotFound(125_000L + it * 5_000)) }
        assertEquals(PhoneConnectPolicy.Action.ResetDongle(45_000), r.onNotFound(150_000))
        r.onInit()
        repeat(20) { assertEquals(PhoneConnectPolicy.Action.Retry(5_000), r.onNotFound(185_000L + it * 5_000)) }
    }

    @Test
    fun resetWithoutSeenUnplugged() {
        val p = PhoneConnectPolicy()
        p.onInit()
        repeat(5) { assertEquals(PhoneConnectPolicy.Action.Retry(5_000), p.onNotFound(it * 5_000L)) }
        assertEquals(PhoneConnectPolicy.Action.ResetDongle(30_000), p.onNotFound(25_000))
    }

    @Test
    fun ownResetCountsAsFirst() {
        val p = PhoneConnectPolicy()
        p.onOwnReset(0)
        p.onInit()
        repeat(5) { assertEquals(PhoneConnectPolicy.Action.Retry(5_000), p.onNotFound(20_000L + it * 5_000)) }
        assertEquals(PhoneConnectPolicy.Action.ResetDongle(45_000), p.onNotFound(45_000))
    }

    @Test
    fun noResetLongAfterUnplugged() {
        val p = PhoneConnectPolicy()
        p.onUnplugged(0)
        assertEquals(PhoneConnectPolicy.Action.Retry(5_000), p.onNotFound(200_000))
        assertEquals(PhoneConnectPolicy.Action.Retry(5_000), p.onNotFound(205_000))
    }
}

class VideoFitTest {
    @Test
    fun cropsRequestedAreaFromStandardFrame() {
        // 1024x600 requested, AA sent 1280x720, screen 1024x600
        val f = VideoFit.compute(1280, 720, 1024, 600, 1024, 600)
        assertEquals(1280 to 720, f.surfaceW to f.surfaceH)
        assertEquals(128f, f.contentLeft)
        assertEquals(60f, f.contentTop)
        // measured mapping: position inside the visible area / whole frame size
        assertEquals(0f, f.normX(128f))
        assertEquals(0.4f, f.normX(128f + 512f))
        assertEquals(0f, f.normX(10f))
    }

    @Test
    fun scalesCroppedAreaToScreen() {
        // 1920x720 requested, AA sent 1920x1080, screen 1280x480
        val f = VideoFit.compute(1920, 1080, 1920, 720, 1280, 480)
        assertEquals(1280 to 720, f.surfaceW to f.surfaceH)
        assertEquals(120f, f.contentTop)
        assertEquals(480f, f.contentH)
    }

    @Test
    fun noCropWhenSizesMatchOrUnknown() {
        val f = VideoFit.compute(1280, 720, 1280, 720, 1280, 800)
        assertEquals(1280 to 720, f.surfaceW to f.surfaceH)
        assertEquals(0f, f.contentLeft)
        val g = VideoFit.compute(1280, 720, 1920, 1080, 1280, 720)
        assertEquals(1280f, g.contentW)
    }
}
