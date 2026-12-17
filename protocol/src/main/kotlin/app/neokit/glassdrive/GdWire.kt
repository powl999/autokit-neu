package app.neokit.glassdrive

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/*
 * GlassDrive stream protocol, shared by GlassDrive (phone) and NeoKit (radio).
 * This file exists verbatim in both repos; only the package line differs
 * (GlassDrive: scripts/sync-wire.sh copies it). Never change the wire format in one repo only:
 * bump GdWire.VERSION and update GdWireTest's golden vectors in both.
 *
 * Byte stream (TCP over Wi-Fi Direct / WLAN, or the USB accessory link):
 *   frame = [type:u8][length:u24 big endian][payload]
 * Radio speaks first (HELLO), the phone answers with HELLO + HMAC proof, the radio confirms with AUTH.
 */
object GdWire {
    const val VERSION = 1
    const val PORT = 47800
    const val MAX_PAYLOAD = (1 shl 24) - 1

    // frame types
    const val HELLO = 1          // both directions, Kv
    const val AUTH = 2           // radio -> phone, Kv
    const val CONTROL = 3        // both directions, Kv with key "t"
    const val PING = 4           // both, [senderMs:i64]
    const val PONG = 5           // both, echo of PING payload
    const val VIDEO_CONFIG = 10  // phone -> radio, H.264 SPS/PPS (Annex B)
    const val VIDEO = 11         // phone -> radio, see Video
    const val AUDIO = 12         // phone -> radio, see Audio (only when the radio said audio=1 in HELLO)
    const val TOUCH = 20         // radio -> phone, see Touch
    const val KEY = 21           // radio -> phone, [code:u16][action:u8]

    // VIDEO flags
    const val FLAG_KEY = 1

    // KEY actions
    const val KEY_DOWN = 0
    const val KEY_UP = 1
    const val KEY_LONG = 2
}

class GdProtocolException(msg: String) : IOException(msg)

/** One frame on the wire. */
class GdFrame(val type: Int, val payload: ByteArray) {
    override fun toString() = "GdFrame(type=$type, ${payload.size} B)"
}

/** Reads frames; one instance per stream, not thread safe. */
class GdReader(private val input: InputStream) {
    private val head = ByteArray(4)
    var bytesRead = 0L
        private set

    /** Blocks for the next frame. Throws EOFException at end of stream. */
    fun read(): GdFrame {
        readFully(head, 4)
        val type = head[0].toInt() and 0xff
        val len = ((head[1].toInt() and 0xff) shl 16) or ((head[2].toInt() and 0xff) shl 8) or (head[3].toInt() and 0xff)
        if (type == 0) throw GdProtocolException("frame type 0")
        val payload = ByteArray(len)
        readFully(payload, len)
        bytesRead += 4 + len
        return GdFrame(type, payload)
    }

    private fun readFully(b: ByteArray, n: Int) {
        var off = 0
        while (off < n) {
            val r = input.read(b, off, n - off)
            if (r < 0) throw EOFException("stream closed")
            off += r
        }
    }
}

/** Writes frames; thread safe (one frame is written atomically). */
class GdWriter(private val out: OutputStream) {
    var bytesWritten = 0L
        private set

    fun write(type: Int, payload: ByteArray, off: Int = 0, len: Int = payload.size) {
        require(type in 1..255) { "type $type" }
        if (len > GdWire.MAX_PAYLOAD) throw GdProtocolException("payload $len too large")
        val head = byteArrayOf(type.toByte(), (len ushr 16).toByte(), (len ushr 8).toByte(), len.toByte())
        synchronized(this) {
            out.write(head)
            out.write(payload, off, len)
            out.flush()
            bytesWritten += 4 + len
        }
    }

    fun write(f: GdFrame) = write(f.type, f.payload)
}

/**
 * Flat key/value map as UTF-8 text: "k=v" lines. '%', '=' and line breaks inside keys and values
 * are percent-escaped. Small, readable in logs, and needs no JSON library on either side.
 */
object Kv {
    fun encode(map: Map<String, String>): ByteArray =
        map.entries.joinToString("\n") { esc(it.key) + "=" + esc(it.value) }.toByteArray(Charsets.UTF_8)

    fun encode(vararg pairs: Pair<String, Any?>): ByteArray =
        encode(pairs.filter { it.second != null }.associate { it.first to it.second.toString() })

    fun decode(bytes: ByteArray): Map<String, String> {
        if (bytes.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (line in String(bytes, Charsets.UTF_8).split('\n')) {
            if (line.isEmpty()) continue
            val i = line.indexOf('=')
            if (i <= 0) continue   // tolerate junk lines
            out[unesc(line.substring(0, i))] = unesc(line.substring(i + 1))
        }
        return out
    }

    private fun esc(s: String): String {
        if (s.none { it == '%' || it == '=' || it == '\n' || it == '\r' }) return s
        val b = StringBuilder(s.length + 8)
        for (c in s) when (c) {
            '%' -> b.append("%25"); '=' -> b.append("%3D"); '\n' -> b.append("%0A"); '\r' -> b.append("%0D")
            else -> b.append(c)
        }
        return b.toString()
    }

    private fun unesc(s: String): String {
        if ('%' !in s) return s
        val b = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%' && i + 2 < s.length) {
                val code = s.substring(i + 1, i + 3).toIntOrNull(16)
                if (code != null) { b.append(code.toChar()); i += 3; continue }
            }
            b.append(c); i++
        }
        return b.toString()
    }
}

/**
 * AUDIO payload: [ptsUs:i64][PCM 16 bit little endian, interleaved]. Rate and channels come once in
 * CONTROL t=audio (rate, ch); t=audioStop ends it. Music of the phone's media apps (AudioCapture).
 */
object Audio {
    const val HEADER = 8

    fun encode(ptsUs: Long, data: ByteArray, off: Int = 0, len: Int = data.size): ByteArray {
        val b = ByteArray(HEADER + len)
        putLong(b, 0, ptsUs)
        System.arraycopy(data, off, b, HEADER, len)
        return b
    }

    fun pts(p: ByteArray) = getLong(p, 0)
}

/** VIDEO payload: [ptsUs:i64][flags:u8][ackTouchSeq:u32][H.264 access unit]. */
object Video {
    const val HEADER = 13

    fun header(ptsUs: Long, flags: Int, ack: Int): ByteArray {
        val b = ByteArray(HEADER)
        putLong(b, 0, ptsUs)
        b[8] = flags.toByte()
        putInt(b, 9, ack)
        return b
    }

    fun encode(ptsUs: Long, flags: Int, ack: Int, data: ByteArray, off: Int = 0, len: Int = data.size): ByteArray {
        val b = ByteArray(HEADER + len)
        header(ptsUs, flags, ack).copyInto(b)
        System.arraycopy(data, off, b, HEADER, len)
        return b
    }

    fun pts(p: ByteArray) = getLong(p, 0)
    fun flags(p: ByteArray) = p[8].toInt() and 0xff
    fun ack(p: ByteArray) = getInt(p, 9)
    fun isKey(p: ByteArray) = flags(p) and GdWire.FLAG_KEY != 0
}

/**
 * TOUCH payload: [seq:u32][action:u8][actionIndex:u8][count:u8] then per pointer
 * [id:u8][x:u16][y:u16]. x/y are normalised to the picture: 0 = left/top, 65535 = right/bottom.
 * action uses MotionEvent's masked action numbers (0 down, 1 up, 2 move, 3 cancel, 5/6 pointer down/up).
 */
class Touch(val seq: Int, val action: Int, val actionIndex: Int, val ids: IntArray, val xs: FloatArray, val ys: FloatArray) {
    val count get() = ids.size

    fun encode(): ByteArray {
        val b = ByteArray(7 + 5 * count)
        putInt(b, 0, seq)
        b[4] = action.toByte(); b[5] = actionIndex.toByte(); b[6] = count.toByte()
        for (i in 0 until count) {
            val o = 7 + 5 * i
            b[o] = ids[i].toByte()
            putShort(b, o + 1, norm(xs[i])); putShort(b, o + 3, norm(ys[i]))
        }
        return b
    }

    companion object {
        const val DOWN = 0; const val UP = 1; const val MOVE = 2; const val CANCEL = 3
        const val POINTER_DOWN = 5; const val POINTER_UP = 6

        fun norm(f: Float): Int = (f.coerceIn(0f, 1f) * 65535f + 0.5f).toInt()

        fun decode(b: ByteArray): Touch {
            if (b.size < 7) throw GdProtocolException("touch too short")
            val n = b[6].toInt() and 0xff
            if (n == 0 || b.size < 7 + 5 * n) throw GdProtocolException("touch pointers $n")
            val ids = IntArray(n); val xs = FloatArray(n); val ys = FloatArray(n)
            for (i in 0 until n) {
                val o = 7 + 5 * i
                ids[i] = b[o].toInt() and 0xff
                xs[i] = getShort(b, o + 1) / 65535f
                ys[i] = getShort(b, o + 3) / 65535f
            }
            return Touch(getInt(b, 0), b[4].toInt() and 0xff, b[5].toInt() and 0xff, ids, xs, ys)
        }
    }
}

object KeyMsg {
    fun encode(code: Int, action: Int) = byteArrayOf((code ushr 8).toByte(), code.toByte(), action.toByte())
    fun code(b: ByteArray) = getShort(b, 0)
    fun action(b: ByteArray) = b[2].toInt() and 0xff
}

object Ping {
    fun encode(ms: Long) = ByteArray(8).also { putLong(it, 0, ms) }
    fun time(b: ByteArray) = getLong(b, 0)
}

/**
 * Pairing code: 12 characters from an unambiguous alphabet, shown as XXXX-XXXX-XXXX (~59 bit).
 * It is the Wi-Fi Direct passphrase and the key of the session HMAC. The radio shows it once,
 * Paul types it into GlassDrive once.
 */
object PairCode {
    const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
    const val LENGTH = 12

    fun generate(rnd: SecureRandom = SecureRandom()): String =
        String(CharArray(LENGTH) { ALPHABET[rnd.nextInt(ALPHABET.length)] })

    /** Upper case, only alphabet characters (dashes, spaces and look-alikes that are not in it drop out). */
    fun normalize(input: String): String = input.uppercase().filter { it in ALPHABET }

    fun isValid(code: String) = code.length == LENGTH && code.all { it in ALPHABET }

    fun display(code: String) = code.chunked(4).joinToString("-")

    /** Wi-Fi Direct group name, derived so the phone needs only the code. Must start with "DIRECT-xy". */
    fun networkName(code: String): String {
        val h = sha256("glassdrive-net:$code".toByteArray())
        val tag = String(CharArray(4) { ALPHABET[(h[it].toInt() and 0xff) % ALPHABET.length] })
        return "DIRECT-GD-GlassDrive-$tag"
    }

    fun passphrase(code: String) = "gd-$code"   // 15 chars, WPA2 needs 8..63
}

/** Session proof: HMAC-SHA256 over fresh nonces with a key derived from the pairing code. */
object GdAuth {
    fun key(code: String): ByteArray = sha256("glassdrive-pair:$code".toByteArray())

    fun nonce(rnd: SecureRandom = SecureRandom()) = ByteArray(16).also { rnd.nextBytes(it) }

    fun phoneProof(key: ByteArray, radioNonce: ByteArray, phoneNonce: ByteArray) = hmac(key, "P".toByteArray() + radioNonce + phoneNonce)
    fun radioProof(key: ByteArray, radioNonce: ByteArray, phoneNonce: ByteArray) = hmac(key, "R".toByteArray() + phoneNonce + radioNonce)

    fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }

    /** Constant-time compare. */
    fun same(a: ByteArray, b: ByteArray) = MessageDigest.isEqual(a, b)
}

/** What the radio wants to see: picture size, density, frame rate and bitrate ceiling. */
data class GdProfile(val width: Int, val height: Int, val dpi: Int, val fps: Int, val maxKbps: Int) {
    fun toKv() = mapOf("w" to "$width", "h" to "$height", "dpi" to "$dpi", "fps" to "$fps", "kbps" to "$maxKbps")

    companion object {
        fun fromKv(m: Map<String, String>): GdProfile? {
            val w = m["w"]?.toIntOrNull() ?: return null
            val h = m["h"]?.toIntOrNull() ?: return null
            if (w !in 160..4096 || h !in 120..4096) return null
            return GdProfile(w and 1.inv(), h and 1.inv(), (m["dpi"]?.toIntOrNull() ?: 160).coerceIn(80, 640),
                (m["fps"]?.toIntOrNull() ?: 30).coerceIn(10, 60), (m["kbps"]?.toIntOrNull() ?: 8000).coerceIn(500, 40000))
        }
    }
}

/**
 * Handshake: radio HELLO (role, nonce, profile, open) -> phone HELLO (role, nonce, mac, info)
 * -> radio AUTH (ok, mac | err). "open" = the radio has no pairing code yet (setup/test only);
 * both sides then use the empty code.
 */
object GdHandshake {
    fun radioHello(name: String, nonce: ByteArray, profile: GdProfile, open: Boolean, extra: Map<String, String> = emptyMap()): ByteArray =
        Kv.encode(linkedMapOf("v" to "${GdWire.VERSION}", "role" to "radio", "name" to name, "nonce" to nonce.toHex(),
            "open" to if (open) "1" else "0") + profile.toKv() + extra)

    /** Phone side. Returns (HELLO payload, the radio proof to expect in AUTH). */
    fun phoneAnswer(code: String, radioHello: Map<String, String>, nonce: ByteArray, info: Map<String, String>): Pair<ByteArray, ByteArray> {
        if (radioHello["role"] != "radio") throw GdProtocolException("not a radio")
        val v = radioHello["v"]?.toIntOrNull() ?: 0
        if (v != GdWire.VERSION) throw GdProtocolException("protocol $v, need ${GdWire.VERSION}")
        val rn = radioHello["nonce"]?.hexToBytes() ?: throw GdProtocolException("no nonce")
        val key = GdAuth.key(if (radioHello["open"] == "1") "" else code)
        val hello = Kv.encode(linkedMapOf("v" to "${GdWire.VERSION}", "role" to "phone", "nonce" to nonce.toHex(),
            "mac" to GdAuth.phoneProof(key, rn, nonce).toHex()) + info)
        return hello to GdAuth.radioProof(key, rn, nonce)
    }

    /** Radio side. Returns (accepted, AUTH payload). */
    fun radioCheck(code: String?, radioNonce: ByteArray, phoneHello: Map<String, String>): Pair<Boolean, ByteArray> {
        fun no(err: String) = false to Kv.encode("ok" to "0", "err" to err)
        if (phoneHello["role"] != "phone") return no("role")
        val v = phoneHello["v"]?.toIntOrNull() ?: 0
        if (v != GdWire.VERSION) return no("version $v")
        val pn = runCatching { phoneHello["nonce"]!!.hexToBytes() }.getOrNull() ?: return no("nonce")
        val mac = runCatching { phoneHello["mac"]!!.hexToBytes() }.getOrNull() ?: return no("mac")
        val key = GdAuth.key(code ?: "")
        if (!GdAuth.same(mac, GdAuth.phoneProof(key, radioNonce, pn))) return no("code")
        return true to Kv.encode("ok" to "1", "mac" to GdAuth.radioProof(key, radioNonce, pn).toHex())
    }

    /** Phone side: checks AUTH. Throws with the radio's reason on refusal. */
    fun phoneVerify(auth: Map<String, String>, expected: ByteArray) {
        if (auth["ok"] != "1") throw GdProtocolException("radio refused: ${auth["err"] ?: "?"}")
        val mac = runCatching { auth["mac"]!!.hexToBytes() }.getOrNull() ?: throw GdProtocolException("no radio proof")
        if (!GdAuth.same(mac, expected)) throw GdProtocolException("radio proof wrong")
    }
}

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }
fun String.hexToBytes(): ByteArray {
    if (length % 2 != 0) throw GdProtocolException("hex length")
    return ByteArray(length / 2) { i ->
        val v = substring(2 * i, 2 * i + 2).toIntOrNull(16) ?: throw GdProtocolException("hex")
        v.toByte()
    }
}

internal fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)

internal fun putLong(b: ByteArray, o: Int, v: Long) { for (i in 0 until 8) b[o + i] = (v ushr (56 - 8 * i)).toByte() }
internal fun getLong(b: ByteArray, o: Int): Long { var v = 0L; for (i in 0 until 8) v = (v shl 8) or (b[o + i].toLong() and 0xff); return v }
internal fun putInt(b: ByteArray, o: Int, v: Int) { for (i in 0 until 4) b[o + i] = (v ushr (24 - 8 * i)).toByte() }
internal fun getInt(b: ByteArray, o: Int): Int { var v = 0; for (i in 0 until 4) v = (v shl 8) or (b[o + i].toInt() and 0xff); return v }
internal fun putShort(b: ByteArray, o: Int, v: Int) { b[o] = (v ushr 8).toByte(); b[o + 1] = v.toByte() }
internal fun getShort(b: ByteArray, o: Int): Int = ((b[o].toInt() and 0xff) shl 8) or (b[o + 1].toInt() and 0xff)
