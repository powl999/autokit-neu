package app.neokit.logic

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SunTest {
    private val berlin = ZoneId.of("Europe/Berlin")
    private val lat = 52.52; private val lon = 13.405

    private fun local(ms: Long?) = java.time.Instant.ofEpochMilli(ms!!).atZone(berlin).toLocalTime()

    /** within 2 minutes of hh:mm */
    private fun near(ms: Long?, hh: Int, mm: Int) {
        val t = local(ms)
        val d = abs(t.hour * 60 + t.minute + t.second / 60.0 - (hh * 60 + mm + 0.5))
        assertTrue(d <= 2.0, "got $t, expected ${"%02d:%02d".format(hh, mm)}")
    }

    @Test
    fun berlinMatchesReference() {
        // reference: timeanddate.com, Berlin, fetched 14.12.2026
        val s = SunCalc.day(LocalDate.of(2026, 6, 21), lat, lon)
        near(s.civilDawn, 3, 53); near(s.sunrise, 4, 43); near(s.sunset, 21, 33); near(s.civilDusk, 22, 23)
        val w = SunCalc.day(LocalDate.of(2026, 12, 21), lat, lon)
        near(w.civilDawn, 7, 33); near(w.sunrise, 8, 14); near(w.sunset, 15, 54); near(w.civilDusk, 16, 35)
    }

    @Test
    fun polarNight() {
        val s = SunCalc.day(LocalDate.of(2026, 12, 21), 78.2, 15.6)   // Svalbard
        assertNull(s.sunrise)
    }

    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int) = LocalDateTime.of(y, mo, d, h, mi).atZone(berlin).toInstant().toEpochMilli()

    @Test
    fun smoothRampThroughTwilight() {
        val dm = Dimmer()
        assertEquals(0f, dm.nightness(at(2026, 12, 21, 12, 0), lat, lon, berlin, 420, 1200))
        assertEquals(1f, dm.nightness(at(2026, 12, 21, 20, 0), lat, lon, berlin, 420, 1200))
        val mid = dm.nightness(at(2026, 12, 21, 16, 14), lat, lon, berlin, 420, 1200)   // between sunset and dusk
        assertTrue(mid in 0.3f..0.7f, "mid=$mid")
        val early = dm.nightness(at(2026, 12, 21, 16, 0), lat, lon, berlin, 420, 1200)
        assertTrue(early < mid)
        // offset +60 min: at 16:14 it is still day
        assertEquals(0f, Dimmer(offsetMin = 60).nightness(at(2026, 12, 21, 16, 14), lat, lon, berlin, 420, 1200))
    }

    @Test
    fun clockFallbackWithoutPosition() {
        val dm = Dimmer(fallbackRampMin = 30)
        assertEquals(0f, dm.nightness(at(2026, 12, 21, 12, 0), null, null, berlin, 420, 1200))
        assertEquals(1f, dm.nightness(at(2026, 12, 21, 23, 0), null, null, berlin, 420, 1200))
        val ramp = dm.nightness(at(2026, 12, 21, 20, 15), null, null, berlin, 420, 1200)
        assertTrue(ramp in 0.3f..0.7f, "ramp=$ramp")
        assertEquals(200, Dimmer.brightness(0f, 200, 40)); assertEquals(40, Dimmer.brightness(1f, 200, 40))
    }

    @Test
    fun overrideLastsUntilNextSwitch() {
        val o = NightOverride()
        o.set(night = true, autoNow = false)
        assertTrue(o.apply(false))
        assertTrue(o.apply(false))
        assertTrue(o.apply(true))      // auto switched to night: override ends, value = auto
        assertFalse(o.active)
        assertFalse(o.apply(false))
    }
}

class TripTest {
    @Test
    fun gpsDriveCountsAndStandstillDoesNotWander() {
        val tc = TripComputer()
        var t = 0L
        // 60 s at 36 km/h = 600 m, GPS 1 Hz
        repeat(61) { tc.sample(t, 36f, SpeedSource.GPS, stepM = 10.0, accuracyM = 5f); t += 1000 }
        // 5 minutes standing with GPS noise: 0.5–2 km/h and jumps of a few metres
        repeat(300) { i -> tc.sample(t, (i % 4) * 0.6f, SpeedSource.GPS, stepM = 3.0 + i % 5, accuracyM = 12f); t += 1000 }
        assertEquals(600.0, tc.a.distM, 1.0)
        assertEquals(60_000L, tc.a.driveMs)
        assertEquals(300_000L, tc.a.standMs)
        assertEquals(36f, tc.a.maxKmh)
        assertEquals(36f, tc.a.avgKmh, 0.5f)
    }

    @Test
    fun gpsJumpCappedAndBadAccuracyIgnored() {
        val tc = TripComputer()
        tc.sample(0, 50f, SpeedSource.GPS, 0.0, 5f)
        tc.sample(1000, 50f, SpeedSource.GPS, 400.0, 5f)          // jump: capped at speed*1.5+5
        assertEquals(50 / 3.6 * 1.5 + 5, tc.a.distM, 0.01)
        tc.sample(2000, 50f, SpeedSource.GPS, 14.0, 80f)          // poor accuracy: standing time, no distance
        assertEquals(50 / 3.6 * 1.5 + 5, tc.a.distM, 0.01)
    }

    @Test
    fun obdPreferredOverGps() {
        val tc = TripComputer()
        tc.sample(0, 72f, SpeedSource.OBD); tc.sample(1000, 72f, SpeedSource.OBD)
        tc.sample(1500, 72f, SpeedSource.GPS, 10.0, 5f)           // ignored while OBD is live
        tc.sample(2000, 72f, SpeedSource.OBD)
        assertEquals(40.0, tc.a.distM, 0.01)
    }

    @Test
    fun surviveRestartAndPowerCut() {
        val tc = TripComputer()
        repeat(11) { tc.sample(it * 1000L, 36f, SpeedSource.OBD) }
        tc.setTank(40f)
        tc.b.reset(5)
        val saved = tc.encode()
        // power cut: a new process restores from the last saved text
        val n = TripComputer()
        n.restore(saved, now = 99, keepSession = false)
        assertEquals(tc.a.distM, n.a.distM, 1e-6)
        assertEquals(0.0, n.b.distM, 1e-6)
        assertEquals(0.0, n.session.distM, 1e-6)                    // "since start" restarts
        assertEquals(40f, n.tankL)
        n.restore("garbage\na=1,2", 0, false)                       // broken file: no crash
    }

    @Test
    fun range() {
        val tc = TripComputer()
        assertNull(tc.rangeKm(6f))
        tc.setTank(30f)
        assertEquals(500f, tc.rangeKm(6f)!!, 0.01f)
        repeat(101) { tc.sample(it * 1000L, 360f, SpeedSource.OBD) }  // 10 km
        assertEquals(490f, tc.rangeKm(6f)!!, 0.5f)
    }
}

class AccelTest {
    private fun run(timer: AccelTimer, samples: List<Pair<Long, Float>>) = samples.forEach { timer.sample(it.first, it.second) }

    @Test
    fun zeroToHundredInterpolated() {
        val t = AccelTimer(0f, 100f)
        // stand 3 s, then constant 10 km/h per second starting exactly at t = 3.0 s, GPS samples at x.5 s
        val s = ArrayList<Pair<Long, Float>>()
        for (i in 0..5) s += i * 500L to 0f                         // up to 2.5 s standing
        var ms = 3500L
        while (ms <= 14_500) { s += ms to (ms - 3000) / 100f; ms += 1000 }
        run(t, s)
        assertEquals(AccelTimer.State.DONE, t.state)
        assertTrue(kotlin.math.abs(t.resultMs - 10_000L) <= 60, "result=${t.resultMs}")                       // exact answer 10.0 s
        assertTrue(t.curve.size > 5)
    }

    @Test
    fun hundredToTwoHundredInterpolates() {
        val t = AccelTimer(100f, 200f)
        val s = ArrayList<Pair<Long, Float>>()
        var ms = 0L; var v = 80f
        while (v < 215f) { s += ms to v; ms += 1000; v += 7f }     // 7 km/h per s
        run(t, s)
        assertEquals(AccelTimer.State.DONE, t.state)
        assertTrue(kotlin.math.abs(t.resultMs - (100_000 / 7.0).toLong()) <= 5, "result=${t.resultMs}")
    }

    @Test
    fun abortsOnBrakingAndGap() {
        val t = AccelTimer(0f, 60f)
        run(t, listOf(0L to 0f, 600L to 0f, 1200L to 0f, 2000L to 10f, 3000L to 20f, 4000L to 5f))
        assertEquals(AccelTimer.State.ABORTED, t.state)
        val g = AccelTimer(0f, 60f)
        run(g, listOf(0L to 0f, 1200L to 0f, 2000L to 10f, 3000L to 20f, 7000L to 50f))
        assertEquals(AccelTimer.State.ABORTED, g.state)
    }

    @Test
    fun notReadyWithoutStandstill() {
        val t = AccelTimer(0f, 100f)
        run(t, listOf(0L to 30f, 1000L to 40f))
        assertEquals(AccelTimer.State.IDLE, t.state)
    }
}

class WidgetGridTest {
    @Test
    fun placeMoveResizeRemovePersist() {
        val g = WidgetGrid(6, 3)
        val a = g.add("clock", 2, 1)!!
        val b = g.add("player", 3, 2)!!
        assertEquals(0 to 0, a.x to a.y)
        assertEquals(2 to 0, b.x to b.y)
        assertFalse(g.move(a.id, 2, 0))                             // overlap
        assertTrue(g.move(a.id, 0, 2))
        assertFalse(g.resize(b.id, 5, 2))                           // leaves the grid
        assertTrue(g.resize(b.id, 4, 2))
        val text = g.encode()
        val g2 = WidgetGrid(6, 3); g2.decode(text + "\nbroken|line\n9|x|0|2|1|1")   // last one overlaps a
        assertEquals(g.widgets, g2.widgets)
        assertTrue(g2.remove(a.id))
        assertNotNull(g2.add("trip", 2, 1))
    }

    @Test
    fun fullPageFallsBackToSmall() {
        val g = WidgetGrid(2, 1)
        assertNotNull(g.add("a", 1, 1))
        assertEquals(1, g.add("b", 2, 1)!!.w)                       // no room for 2x1 → 1x1
        assertNull(g.add("c", 1, 1))
    }
}
