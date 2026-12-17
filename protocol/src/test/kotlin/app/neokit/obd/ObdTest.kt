package app.neokit.obd

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ElmParserTest {
    @Test
    fun decodesValuesWithAndWithoutSpaces() {
        assertEquals(1726f, ElmParser.value(Pid.RPM, ElmParser.data("41 0C 1A F8", 0x41, 0x0C)!!))
        assertEquals(1726f, ElmParser.value(Pid.RPM, ElmParser.data("SEARCHING...\r410C1AF8", 0x41, 0x0C)!!))
        assertEquals(50f, ElmParser.value(Pid.COOLANT, ElmParser.data("41 05 5A", 0x41, 0x05)!!))
        assertEquals(12.34f, ElmParser.value(Pid.MAF, ElmParser.data("41 10 04 D2", 0x41, 0x10)!!)!!, 0.001f)
        assertEquals(12.6f, ElmParser.voltage("12.6V"))
        assertEquals(14.2f, ElmParser.moduleVoltage(ElmParser.data("41 42 37 78", 0x41, 0x42)!!)!!, 0.001f)   // 0x3778 = 14200 mV
        assertNull(ElmParser.moduleVoltage(intArrayOf(0xFF, 0xFF)))   // 65.5 V is garbage
        assertEquals("NO DATA", ElmParser.error("NO DATA"))
        assertEquals("?", ElmParser.error("?"))
        assertNull(ElmParser.error("41 0D 32"))
    }

    @Test
    fun supportMask() {
        val s = ElmParser.supported(0, intArrayOf(0x18, 0x3B, 0x80, 0x13))
        assertEquals(setOf(0x04, 0x05, 0x0B, 0x0C, 0x0D, 0x0F, 0x10, 0x11, 0x1C, 0x1F, 0x20), s)
    }

    @Test
    fun troubleCodes() {
        assertEquals(listOf("P0133", "P0220"), ElmParser.dtcs("43 02 01 33 02 20", 3, can = true))
        assertEquals(listOf("P0133", "C0220"), ElmParser.dtcs("43 01 33 42 20 00 00", 3, can = false))
        assertEquals(emptyList(), ElmParser.dtcs("43 00", 3, can = true))
        val multi = "00A\r0: 43 04 01 71 04 20\r1: 03 01 01 00 00 00 00"
        assertEquals(listOf("P0171", "P0420", "P0301", "P0100"), ElmParser.dtcs(multi, 3, can = true))
        assertEquals("Gemisch zu mager (Bank 1)", DtcText.of("P0171"))
        assertTrue(DtcText.of("P1234").startsWith("Herstellerspezifisch"))
    }

    @Test
    fun fuelModel() {
        val petrol = FuelModel(diesel = false, displacementL = 1.4f)
        // 10 g/s air → 10*3600/(14.7*745) = 3.29 l/h; at 60 km/h = 5.5 l/100 km
        assertEquals(3.287f, petrol.litresPerHour(mapOf(Pid.MAF to 10f))!!, 0.01f)
        assertEquals(5.48f, petrol.per100(mapOf(Pid.MAF to 10f), 60f)!!, 0.02f)
        assertNotNull(petrol.litresPerHour(mapOf(Pid.MAP to 40f, Pid.RPM to 2000f, Pid.IAT to 20f)))
        val diesel = FuelModel(diesel = true, displacementL = 1.6f)
        assertNull(diesel.litresPerHour(mapOf(Pid.MAF to 10f)))
        assertEquals(4f, diesel.litresPerHour(mapOf(Pid.FUEL_RATE to 4f)))
        // output estimate: petrol 3.287 l/h × 2.7 kW per l/h; diesel only with a reported fuel rate
        assertEquals(8.87f, petrol.powerKw(mapOf(Pid.MAF to 10f))!!, 0.01f)
        assertNull(diesel.powerKw(mapOf(Pid.MAF to 10f)))
        assertEquals(13.6f, diesel.powerKw(mapOf(Pid.FUEL_RATE to 4f))!!, 0.01f)
    }
}

class TrendTest {
    @Test
    fun ringsAroundKeepingOrder() {
        val t = Trend(3)
        assertEquals(emptyList<Float>(), t.series())
        t.add(1f); t.add(2f)
        assertEquals(listOf(1f, 2f), t.series())
        t.add(3f); t.add(4f); t.add(5f)
        assertEquals(listOf(3f, 4f, 5f), t.series())   // the two oldest fell out
        t.clear()
        assertEquals(emptyList<Float>(), t.series())
    }

    @Test
    fun tinyCapacity() {
        val t = Trend(1)
        t.add(7f); t.add(8f)
        assertEquals(listOf(8f), t.series())
    }
}

class ObdSessionTest {
    private class Rec : ObdSession.Listener {
        val states = java.util.concurrent.CopyOnWriteArrayList<ObdSession.State>()
        @Volatile var last: Map<Pid, Float> = emptyMap()
        val gotValues = CountDownLatch(3)
        override fun state(s: ObdSession.State, detail: String) { states += s }
        override fun values(v: Map<Pid, Float>) { last = v; gotValues.countDown() }
    }

    @Test
    fun connectReadAndOnlySupported() {
        val mock = MockElm327(noDataRate = 0f, hasMaf = false)
        val rec = Rec()
        val s = ObdSession({ mock }, rec, sleep = { Thread.sleep(1) })
        s.minRoundMs = 1; s.slowEvery = 1
        s.start()
        assertTrue(rec.gotValues.await(5, TimeUnit.SECONDS))
        assertTrue(Pid.RPM in s.supported && Pid.MAF !in s.supported && Pid.FUEL_RATE !in s.supported)
        assertNotNull(rec.last[Pid.RPM]); assertNotNull(rec.last[Pid.VOLTAGE]); assertNotNull(rec.last[Pid.COOLANT])
        assertEquals("6", s.protocol)
        s.stop()
        assertTrue(mock.lowPower, "adapter must be put to sleep on stop")
    }

    @Test
    fun readAndClearCodesNeedsConfirmation() {
        val mock = MockElm327(noDataRate = 0f)
        val rec = Rec()
        val s = ObdSession({ mock }, rec, sleep = { Thread.sleep(1) })
        s.minRoundMs = 1
        s.start()
        assertTrue(rec.gotValues.await(5, TimeUnit.SECONDS))
        val read = CountDownLatch(1); var codes: List<String>? = null
        s.readDtcs { st, _, _ -> codes = st; read.countDown() }
        assertTrue(read.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("P0171", "P0420", "P0301"), codes)
        var refused = ""
        s.clearDtcs(confirmed = false) { _, m -> refused = m }
        assertEquals("nicht bestätigt", refused)
        assertEquals(0, mock.cleared)
        val cl = CountDownLatch(1); var ok = false
        s.clearDtcs(confirmed = true) { r, _ -> ok = r; cl.countDown() }
        assertTrue(cl.await(5, TimeUnit.SECONDS))
        assertTrue(ok); assertEquals(1, mock.cleared); assertTrue(mock.dtcs.isEmpty())
        s.stop()
    }

    @Test
    fun reconnectsAfterDrop() {
        var opened = 0
        val rec = Rec()
        val s = ObdSession({ opened++; MockElm327(noDataRate = 0f, dropAfter = if (opened == 1) 15 else -1) }, rec, sleep = { Thread.sleep(1) })
        s.minRoundMs = 1
        s.start()
        val deadline = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < deadline && !(opened >= 2 && s.state == ObdSession.State.RUNNING)) Thread.sleep(5)
        s.stop()
        assertTrue(opened >= 2, "opened=$opened")
        assertTrue(ObdSession.State.RECONNECT_WAIT in rec.states)
        assertTrue(s.lastError.contains("abgebrochen"))
    }

    @Test
    fun ignitionOffGivesCleanError() {
        val rec = Rec()
        val s = ObdSession({ MockElm327(ignitionOn = false) }, rec, sleep = { })
        s.maxAttempts = 2
        s.start()
        val deadline = System.currentTimeMillis() + 3000
        while (System.currentTimeMillis() < deadline && s.state != ObdSession.State.FAILED) Thread.sleep(5)
        assertEquals(ObdSession.State.FAILED, s.state)
        assertTrue(s.lastError.contains("UNABLE TO CONNECT"))
        s.stop()
    }

    @Test
    fun timeoutsLeadToReconnect() {
        val rec = Rec()
        var opened = 0
        val s = ObdSession({ opened++; MockElm327(noDataRate = 0f, timeoutRate = if (opened == 1) 1f else 0f) }, rec, sleep = { })
        s.start()
        val deadline = System.currentTimeMillis() + 3000
        while (System.currentTimeMillis() < deadline && opened < 2) Thread.sleep(5)
        s.stop()
        assertTrue(opened >= 2)
    }

    @Test
    fun writingCommandsRefused() {
        val s = ObdSession({ MockElm327() }, Rec())
        val m = ObdSession::class.java.getDeclaredMethod("cmd", String::class.java, Long::class.javaPrimitiveType)
        m.isAccessible = true
        val e = assertFailsWith<java.lang.reflect.InvocationTargetException> { m.invoke(s, "2E F1 90", 100L) }
        assertTrue(e.targetException is IllegalArgumentException)
    }
}
