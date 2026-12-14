package app.neokit.bridge

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Phone bridge protocol, version [VERSION]. Frame = 4 byte length (big endian) + UTF-8 JSON object
 * {"v":1,"t":"type","ts":epochMs,"d":{...}}. Unknown types are ignored by the receiver, so new
 * types can be added without breaking older apps. This file is shared 1:1 with the phone app
 * (module :handy uses this module directly).
 */
object Bridge {
    const val VERSION = 1
    const val MAX_FRAME = 64 * 1024
    /** RFCOMM service of the radio (own UUID, not a standard profile). */
    const val UUID = "6f6b2a10-5e1c-4c55-9a8e-6e656f6b6974"
    const val SERVICE_NAME = "NeoKit-Bridge"

    object T {
        const val HELLO = "hello"; const val AUTH = "auth"; const val PAIR = "pair"; const val PAIR_OK = "pair_ok"
        const val HEARTBEAT = "heartbeat"; const val POSITION = "position"; const val WEATHER = "weather"
        const val PHONE_STATUS = "phone_status"; const val ERROR = "error"; const val PING = "ping"; const val PONG = "pong"
        /** {"on":true|false} radio→phone asks for internet sharing; phone answers {"ok":bool,"why":".."} */
        const val NET = "net"
    }
}

data class Msg(val type: String, val data: Map<String, Any?> = emptyMap(), val ts: Long = System.currentTimeMillis(), val v: Int = Bridge.VERSION) {
    fun encode(): ByteArray = Json.write(mapOf("v" to v, "t" to type, "ts" to ts, "d" to data)).toByteArray(Charsets.UTF_8)

    companion object {
        /** null = not a valid message (caller drops it). */
        fun decode(b: ByteArray): Msg? = runCatching {
            @Suppress("UNCHECKED_CAST")
            val m = Json.parse(String(b, Charsets.UTF_8)) as Map<String, Any?>
            Msg(m.str("t")!!, m.obj("d") ?: emptyMap(), m.num("ts")?.toLong() ?: 0L, m.num("v")?.toInt() ?: 0)
        }.getOrNull()
    }
}

/** Length-prefixed frames on a byte stream. */
object Frames {
    /** Returns the bytes written (header included). */
    fun write(out: OutputStream, m: Msg): Int {
        val b = m.encode()
        require(b.size <= Bridge.MAX_FRAME) { "frame too large" }
        val h = byteArrayOf((b.size ushr 24).toByte(), (b.size ushr 16).toByte(), (b.size ushr 8).toByte(), b.size.toByte())
        synchronized(out) { out.write(h + b); out.flush() }
        return b.size + 4
    }

    /** Binary frame (network streams): highest bit of the length set, payload raw. */
    class Bin(val data: ByteArray)
    private const val BIN = 0x80000000.toInt()

    fun writeBin(out: OutputStream, b: ByteArray): Int {
        require(b.size in 1..Bridge.MAX_FRAME) { "frame size" }
        val n = b.size or BIN
        val h = byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte())
        synchronized(out) { out.write(h); out.write(b); out.flush() }
        return b.size + 4
    }

    /** Blocks for one frame. Broken length → IOException (connection is rebuilt); bad JSON → null (frame dropped). */
    fun read(inp: InputStream): Msg? = readAny(inp) as? Msg

    /** Like [read], but binary frames come back as [Bin]. */
    fun readAny(inp: InputStream): Any? {
        val d = DataInputStream(inp)
        val raw = try { d.readInt() } catch (e: EOFException) { throw IOException("closed") }
        val bin = raw and BIN != 0
        val len = raw and BIN.inv()
        if (len < (if (bin) 1 else 2) || len > Bridge.MAX_FRAME) throw IOException("protocol error: frame length $len")
        val b = ByteArray(len)
        d.readFully(b)
        return if (bin) Bin(b) else Msg.decode(b)
    }

    /** Incremental reader for tests and non-blocking sources. */
    class Reader {
        private val buf = ByteArrayOutputStream()
        fun feed(bytes: ByteArray): List<Msg?> {
            buf.write(bytes)
            val out = ArrayList<Msg?>()
            var all = buf.toByteArray()
            while (all.size >= 4) {
                val len = ((all[0].toInt() and 255) shl 24) or ((all[1].toInt() and 255) shl 16) or ((all[2].toInt() and 255) shl 8) or (all[3].toInt() and 255)
                if (len < 2 || len > Bridge.MAX_FRAME) throw IOException("protocol error: frame length $len")
                if (all.size < 4 + len) break
                out += Msg.decode(all.copyOfRange(4, 4 + len))
                all = all.copyOfRange(4 + len, all.size)
            }
            buf.reset(); buf.write(all)
            return out
        }
    }
}

/** Weather for the widget: now plus the next hours. Temperatures °C, wind km/h, WMO weather codes. */
data class Weather(
    val at: Long,                   // when the phone fetched it
    val tempC: Double, val code: Int, val windKmh: Double, val isDay: Boolean,
    val hours: List<Hour>,
    val source: String = "open-meteo.com",
) {
    data class Hour(val t: Long, val tempC: Double, val code: Int, val rainPct: Int)

    fun toMap(): Map<String, Any?> = mapOf("at" to at, "temp" to tempC, "code" to code, "wind" to windKmh, "day" to isDay, "src" to source,
        "hours" to hours.map { mapOf("t" to it.t, "temp" to it.tempC, "code" to it.code, "rain" to it.rainPct) })

    companion object {
        fun from(m: Map<String, Any?>): Weather? = runCatching {
            @Suppress("UNCHECKED_CAST")
            val hs = (m.list("hours") ?: emptyList()).map { it as Map<String, Any?> }.map {
                Hour(it.num("t")!!.toLong(), it.num("temp")!!, it.num("code")!!.toInt(), it.num("rain")?.toInt() ?: 0)
            }
            Weather(m.num("at")!!.toLong(), m.num("temp")!!, m.num("code")!!.toInt(), m.num("wind") ?: 0.0, m["day"] as? Boolean ?: true, hs, m.str("src") ?: "")
        }.getOrNull()

        /** German short text for WMO weather codes (as used by Open-Meteo). */
        fun text(code: Int): String = when (code) {
            0 -> "klar"; 1 -> "überwiegend klar"; 2 -> "teils bewölkt"; 3 -> "bedeckt"
            45, 48 -> "Nebel"; 51, 53, 55 -> "Nieselregen"; 56, 57 -> "gefrierender Niesel"
            61, 63, 65 -> "Regen"; 66, 67 -> "gefrierender Regen"; 71, 73, 75, 77 -> "Schnee"
            80, 81, 82 -> "Regenschauer"; 85, 86 -> "Schneeschauer"; 95 -> "Gewitter"; 96, 99 -> "Gewitter mit Hagel"
            else -> "—"
        }
    }
}
