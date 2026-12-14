package app.neokit.bridge

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JsonTest {
    @Test
    fun roundTrip() {
        val v = mapOf("a" to 1L, "b" to 2.5, "s" to "Grüße \"x\"\n\\", "l" to listOf(true, null, 3L), "o" to mapOf("k" to "v"))
        assertEquals(v, Json.parse(Json.write(v)))
        assertEquals(mapOf("u" to "é"), Json.parse("{\"u\":\"\\u00e9\"}"))
    }

    @Test
    fun rejectsGarbage() {
        for (s in listOf("{", "{\"a\":}", "[1,]", "tru", "{\"a\":1}x", "\"open", "[".repeat(40) + "]".repeat(40)))
            assertFailsWith<Json.ParseError>(s) { Json.parse(s) }
    }
}

class FrameTest {
    @Test
    fun framesAndBrokenData() {
        val out = ByteArrayOutputStream()
        Frames.write(out, Msg("weather", mapOf("temp" to 3.5)))
        Frames.write(out, Msg("future_type", mapOf("x" to 1L)))
        val inp = ByteArrayInputStream(out.toByteArray())
        assertEquals("weather", Frames.read(inp)!!.type)
        assertEquals("future_type", Frames.read(inp)!!.type)
        // valid length, broken JSON: dropped (null), stream stays in sync
        val bad = byteArrayOf(0, 0, 0, 3, '{'.code.toByte(), 'x'.code.toByte(), '}'.code.toByte())
        assertNull(Frames.read(ByteArrayInputStream(bad)))
        // impossible length: protocol error → reconnect
        assertFailsWith<IOException> { Frames.read(ByteArrayInputStream(byteArrayOf(0x7f, 0, 0, 0))) }
        // incremental reader with split delivery
        val r = Frames.Reader()
        val all = out.toByteArray()
        assertEquals(0, r.feed(all.copyOfRange(0, 5)).size)
        assertEquals(2, r.feed(all.copyOfRange(5, all.size)).size)
    }

    @Test
    fun weatherMap() {
        val w = Weather(1000, 4.5, 61, 12.0, false, listOf(Weather.Hour(2000, 5.0, 3, 40)))
        assertEquals(w, Weather.from(Json.parse(Json.write(w.toMap())) as Map<String, Any?>))
        assertNull(Weather.from(mapOf("temp" to 1.0)))
        assertEquals("Regen", Weather.text(61))
    }
}

class LinkTest {
    private var clock = 0L

    private class Ev : BridgeLink.Events {
        var needCode = 0; var ready = false; var closed = ""; val got = ArrayList<Msg>()
        override fun needCode(peerName: String) { needCode++ }
        override fun ready(peerId: String, peerName: String) { ready = true }
        override fun message(m: Msg) { got += m }
        override fun closed(reason: String) { closed = reason }
    }

    /** Two links wired directly; messages go through encode/decode like on the wire. */
    private inner class Pair(radioStore: SecretStore, phoneStore: SecretStore, pairing: Pairing = Pairing()) {
        val re = Ev(); val pe = Ev()
        lateinit var radio: BridgeLink; lateinit var phone: BridgeLink
        init {
            radio = BridgeLink(BridgeLink.Role.RADIO, "radio-1", "Radio", radioStore, { m -> phone.receive(Msg.decode(m.encode())) }, { clock }, re, pairing = pairing)
            phone = BridgeLink(BridgeLink.Role.PHONE, "phone-1", "Handy", phoneStore, { m -> radio.receive(Msg.decode(m.encode())) }, { clock }, pe)
        }
        fun start() { radio.start(); phone.start() }
    }

    @Test
    fun pairThenReconnectWithSecret() {
        val rs = MemoryStore(); val ps = MemoryStore()
        val p = Pair(rs, ps)
        p.start()
        assertEquals(BridgeLink.State.PAIRING, p.radio.state)
        val code = p.radio.code!!
        assertEquals(6, code.length)
        p.phone.submitCode(code)
        assertTrue(p.re.ready && p.pe.ready)
        assertTrue(rs.secret("phone-1")!!.contentEquals(ps.secret("radio-1")!!))
        // second session: no code needed
        val q = Pair(rs, ps)
        q.start()
        assertTrue(q.re.ready && q.pe.ready)
        assertEquals(0, q.re.needCode)
        // data both ways, unknown type passed to the app, not breaking the link
        q.phone.sendData(Bridge.T.WEATHER, mapOf("temp" to 2L))
        q.phone.sendData("calendar_v2", mapOf("x" to 1L))
        assertEquals(listOf("weather", "calendar_v2"), q.re.got.map { it.type })
        assertEquals(BridgeLink.State.READY, q.radio.state)
    }

    @Test
    fun wrongCodeRejectedAndCodeRenewedAfterThree() {
        val rs = MemoryStore()
        val pairing = Pairing()                       // the radio keeps it across connections
        val codes = ArrayList<String>()
        repeat(3) {
            val p = Pair(rs, MemoryStore(), pairing)
            p.start()
            codes += p.radio.code!!
            p.phone.submitCode(if (p.radio.code == "000000") "111111" else "000000")
            assertTrue(p.re.closed.contains("falscher"))
            assertTrue(!p.pe.ready)
            assertNull(rs.secret("phone-1"))
        }
        assertEquals(codes[0], codes[1]); assertEquals(codes[1], codes[2])   // same code for attempts 1-3
        assertTrue(pairing.code != null && pairing.code != codes[0])           // renewed after the third (1:10^6 equal by chance)
        assertEquals(0, pairing.failures)                                     // reset after the third
        val p = Pair(rs, MemoryStore(), pairing); p.start()
        // right code after renewal works
        p.phone.submitCode(p.radio.code!!)
        assertTrue(p.re.ready)
    }

    @Test
    fun forgedSessionRejected() {
        val rs = MemoryStore(); rs.save("phone-1", ByteArray(32) { 1 })
        val ps = MemoryStore(); ps.save("radio-1", ByteArray(32) { 2 })     // different secret
        val p = Pair(rs, ps)
        p.start()
        assertTrue(p.re.closed.isNotEmpty())
        assertTrue(!p.re.ready && !p.pe.ready)
    }

    @Test
    fun versionMismatchCloses() {
        val e = Ev()
        val l = BridgeLink(BridgeLink.Role.RADIO, "r", "R", MemoryStore(), {}, { clock }, e)
        l.start()
        l.receive(Msg(Bridge.T.HELLO, mapOf("ver" to 99L, "id" to "x", "nonce" to "AAAAAAAAAAAAAAAAAAAAAA=="), v = 99))
        assertTrue(e.closed.contains("Protokollversion"))
    }

    @Test
    fun heartbeatTimeoutAndPing() {
        val rs = MemoryStore(); val ps = MemoryStore()
        rs.save("phone-1", ByteArray(32) { 3 }); ps.save("radio-1", ByteArray(32) { 3 })
        val p = Pair(rs, ps)
        p.start()
        assertTrue(p.re.ready)
        clock += 5; p.phone.ping()
        assertNotNull(p.phone.lastRttMs.takeIf { it >= 0 })
        clock += 16_000; p.radio.tick()                    // heartbeat goes out, phone sees traffic
        clock += 30_000; p.phone.tick()
        assertEquals(BridgeLink.State.READY, p.phone.state)
        clock += 46_000; p.phone.tick()                    // nothing for 46 s → dead
        assertEquals(BridgeLink.State.CLOSED, p.phone.state)
        p.radio.receive(null)                              // after close: ignored
    }

    @Test
    fun backoff() {
        val b = Backoff()
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 16000L, 30000L, 30000L), List(7) { b.next() })
        b.reset(); assertEquals(1000L, b.next())
    }
}

class OpenMeteoTest {
    @Test
    fun parsesRealResponse() {
        // real answer for Berlin, fetched 14.12.2026
        val text = javaClass.getResource("/openmeteo-berlin.json")!!.readText()
        val w = OpenMeteo.parse(text, 5)
        assertEquals(1.1, w.tempC); assertEquals(61, w.code); assertEquals(false, w.isDay)
        assertEquals(8, w.hours.size); assertEquals(1797278400000L, w.hours[0].t); assertEquals(100, w.hours[0].rainPct)
        assertTrue(OpenMeteo.url(52.5249, 13.4).contains("latitude=52.52&longitude=13.40"))
    }
}

class SessionTest {
    @Test
    fun twoSessionsOverPipes() {
        val aIn = java.io.PipedInputStream(1 shl 16); val bOut = java.io.PipedOutputStream(aIn)
        val bIn = java.io.PipedInputStream(1 shl 16); val aOut = java.io.PipedOutputStream(bIn)
        val rs = MemoryStore(); val ps = MemoryStore()
        rs.save("phone", ByteArray(32) { 7 }); ps.save("radio", ByteArray(32) { 7 })
        val st = LinkStats(); val pt = LinkStats()
        val radio = Session(st); val phone = Session(pt)
        val got = java.util.concurrent.LinkedBlockingQueue<Msg>()
        val ev = object : BridgeLink.Events { override fun message(m: Msg) { got += m } }
        val t1 = Thread { radio.run(aIn, aOut, 0, { aIn.close(); aOut.close() }) { send -> BridgeLink(BridgeLink.Role.RADIO, "radio", "R", rs, send, System::currentTimeMillis, ev) } }
        val t2 = Thread { phone.run(bIn, bOut, 0, { bIn.close(); bOut.close() }) { send -> BridgeLink(BridgeLink.Role.PHONE, "phone", "P", ps, send, System::currentTimeMillis, object : BridgeLink.Events {}) } }
        t1.start(); t2.start()
        val end = System.currentTimeMillis() + 3000
        while (phone.link?.state != BridgeLink.State.READY && System.currentTimeMillis() < end) Thread.sleep(10)
        assertEquals(BridgeLink.State.READY, phone.link?.state)
        phone.link!!.ping()
        phone.link!!.sendData(Bridge.T.WEATHER, mapOf("temp" to 1L))
        assertEquals("weather", got.poll(2, java.util.concurrent.TimeUnit.SECONDS)?.type)
        while (pt.lastRtt() < 0 && System.currentTimeMillis() < end) Thread.sleep(10)
        assertTrue(pt.lastRtt() >= 0)
        phone.link!!.close("test")
        bIn.close(); bOut.close()
        t2.join(2000); t1.join(3000)
        assertTrue(!t1.isAlive && !t2.isAlive)
        assertEquals(1, st.drops)
    }
}
