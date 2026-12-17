package app.neokit.glassdrive

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.security.SecureRandom
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/* Shared with NeoKit (same golden vectors): a change here must be made in both repos. */
class GdWireTest {
    @Test fun frameGolden() {
        val out = ByteArrayOutputStream()
        GdWriter(out).write(GdWire.PING, Ping.encode(0x0102030405060708L))
        assertEquals("04000008" + "0102030405060708", out.toByteArray().toHex())
    }

    @Test fun framesRoundTripAndSplitReads() {
        val out = ByteArrayOutputStream()
        val w = GdWriter(out)
        w.write(GdWire.HELLO, Kv.encode("a" to "1"))
        w.write(GdWire.VIDEO, ByteArray(70_000) { it.toByte() })
        w.write(GdWire.PONG, ByteArray(0))
        // a stream that hands out at most 3 bytes per read
        val slow = object : java.io.InputStream() {
            val src = ByteArrayInputStream(out.toByteArray())
            override fun read() = src.read()
            override fun read(b: ByteArray, off: Int, len: Int) = src.read(b, off, minOf(len, 3))
        }
        val r = GdReader(slow)
        assertEquals(GdWire.HELLO, r.read().type)
        val v = r.read()
        assertEquals(70_000, v.payload.size); assertEquals(5.toByte(), v.payload[5])
        assertEquals(0, r.read().payload.size)
        assertFailsWith<EOFException> { r.read() }
        assertEquals(out.size().toLong(), r.bytesRead)
    }

    @Test fun zeroTypeIsRejected() {
        assertFailsWith<GdProtocolException> { GdReader(ByteArrayInputStream(byteArrayOf(0, 0, 0, 0))).read() }
    }

    @Test fun kvEscapes() {
        val m = mapOf("t" to "x", "text" to "a=b%c\nd", "e" to "")
        assertEquals(m, Kv.decode(Kv.encode(m)))
        assertEquals("t=x\nk=1%3D2", String(Kv.encode("t" to "x", "k" to "1=2", "skip" to null)))
        assertEquals(mapOf("a" to "1"), Kv.decode("junk\na=1\n=nokey".toByteArray()))
    }

    @Test fun videoGolden() {
        val p = Video.encode(1_000_000L, GdWire.FLAG_KEY, 7, byteArrayOf(0, 0, 0, 1, 0x65))
        assertEquals("00000000000f4240" + "01" + "00000007" + "0000000165", p.toHex())
        assertEquals(1_000_000L, Video.pts(p)); assertTrue(Video.isKey(p)); assertEquals(7, Video.ack(p))
    }

    @Test fun touchGoldenAndRange() {
        val t = Touch(3, Touch.POINTER_DOWN, 1, intArrayOf(0, 1), floatArrayOf(0f, 1f), floatArrayOf(0.5f, 2f))
        val b = t.encode()
        assertEquals("00000003" + "05" + "01" + "02" + "00" + "0000" + "8000" + "01" + "ffff" + "ffff", b.toHex())
        val d = Touch.decode(b)
        assertEquals(3, d.seq); assertEquals(Touch.POINTER_DOWN, d.action); assertEquals(1, d.actionIndex)
        assertEquals(2, d.count); assertEquals(1f, d.xs[1]); assertEquals(1f, d.ys[1])
        assertEquals(0.5f, d.ys[0], 0.0001f)
        assertFailsWith<GdProtocolException> { Touch.decode(byteArrayOf(0, 0, 0, 1, 0, 0, 2, 0, 0)) }
    }

    @Test fun keyMsg() {
        val b = KeyMsg.encode(231, GdWire.KEY_UP)
        assertEquals("00e701", b.toHex()); assertEquals(231, KeyMsg.code(b)); assertEquals(1, KeyMsg.action(b))
    }

    @Test fun pairCode() {
        val c = PairCode.generate(SecureRandom())
        assertTrue(PairCode.isValid(c))
        assertEquals(c, PairCode.normalize(" " + PairCode.display(c).lowercase() + " "))
        assertEquals("DIRECT-GD-GlassDrive-", PairCode.networkName("ABCDEFGHJKMN").dropLast(4))
        assertEquals(PairCode.networkName("ABCDEFGHJKMN"), PairCode.networkName("ABCDEFGHJKMN"))
        assertTrue(PairCode.passphrase(c).length in 8..63)
        assertFalse(PairCode.isValid("ABCDEFGHJKM0"))
    }

    @Test fun handshakeOkWrongCodeAndOpen() {
        val code = "ABCDEFGHJKMN"
        val rn = GdAuth.nonce(); val pn = GdAuth.nonce()
        val prof = GdProfile(1280, 720, 160, 30, 8000)
        val rh = Kv.decode(GdHandshake.radioHello("K30", rn, prof, open = false))
        assertEquals(prof, GdProfile.fromKv(rh))
        val (hello, expect) = GdHandshake.phoneAnswer(code, rh, pn, mapOf("name" to "A059P"))
        val (ok, auth) = GdHandshake.radioCheck(code, rn, Kv.decode(hello))
        assertTrue(ok)
        GdHandshake.phoneVerify(Kv.decode(auth), expect)

        val (bad, refusal) = GdHandshake.radioCheck("ZZZZZZZZZZZZ", rn, Kv.decode(hello))
        assertFalse(bad)
        assertFailsWith<GdProtocolException> { GdHandshake.phoneVerify(Kv.decode(refusal), expect) }

        // open radio (no code yet): any phone code works, both use the empty key
        val open = Kv.decode(GdHandshake.radioHello("K30", rn, prof, open = true))
        val (h2, e2) = GdHandshake.phoneAnswer(code, open, pn, emptyMap())
        val (ok2, a2) = GdHandshake.radioCheck(null, rn, Kv.decode(h2))
        assertTrue(ok2); GdHandshake.phoneVerify(Kv.decode(a2), e2)
    }

    @Test fun authGolden() {
        // fixed inputs -> fixed proof, so both repos compute the same bytes
        val key = GdAuth.key("ABCDEFGHJKMN")
        val proof = GdAuth.phoneProof(key, ByteArray(16) { 1 }, ByteArray(16) { 2 })
        assertEquals(32, proof.size)
        assertContentEquals(proof, GdAuth.phoneProof(GdAuth.key("ABCDEFGHJKMN"), ByteArray(16) { 1 }, ByteArray(16) { 2 }))
        assertEquals(AUTH_GOLDEN, proof.toHex())
    }

    @Test fun profileClamps() {
        assertEquals(GdProfile(800, 480, 80, 60, 500), GdProfile.fromKv(mapOf("w" to "801", "h" to "480", "dpi" to "10", "fps" to "90", "kbps" to "1")))
        assertEquals(null, GdProfile.fromKv(mapOf("w" to "100", "h" to "480")))
    }

    companion object {
        // computed independently with Python hmac/hashlib; pins the HMAC construction
        const val AUTH_GOLDEN = "7396877b3092447cccfd0131e1f85683f5b9af8c3c96e54f8d00a206a1cdbe99"
    }

    @Test fun audioFrame() {
        val pcm = byteArrayOf(1, 2, 3, 4)
        val p = Audio.encode(123456789L, pcm)
        assertEquals(12, p.size)
        assertEquals(123456789L, Audio.pts(p))
        assertEquals(listOf<Byte>(1, 2, 3, 4), p.drop(Audio.HEADER))
        assertEquals(12, GdWire.AUDIO)
    }
}
