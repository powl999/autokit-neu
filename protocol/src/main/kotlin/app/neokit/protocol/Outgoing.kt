package app.neokit.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Builders for host -> dongle messages. Each returns a complete wire message (header + payload). */
object Outgoing {
    private fun le(size: Int): ByteBuffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    fun heartbeat() = Wire.message(MsgType.HEARTBEAT)

    fun command(code: Int) = Wire.message(MsgType.COMMAND, le(4).putInt(code).array())

    /** OPEN: 7 x u32. format/packetMax/boxVersion/workMode defaults as seen in all public hosts. */
    fun open(width: Int, height: Int, fps: Int, format: Int = 5, packetMax: Int = 49152,
             boxVersion: Int = 2, phoneWorkMode: Int = 2) =
        Wire.message(MsgType.OPEN, le(28).putInt(width).putInt(height).putInt(fps).putInt(format)
            .putInt(packetMax).putInt(boxVersion).putInt(phoneWorkMode).array())

    /** SEND_FILE: u32 nameLen (incl. NUL) | name NUL | u32 contentLen | content. */
    fun sendFile(path: String, content: ByteArray): ByteArray {
        val name = path.toByteArray(Charsets.US_ASCII) + 0
        val b = le(4 + name.size + 4 + content.size)
        b.putInt(name.size).put(name).putInt(content.size).put(content)
        return Wire.message(MsgType.SEND_FILE, b.array())
    }

    fun sendInt(path: String, value: Int) = sendFile(path, le(4).putInt(value).array())
    fun sendString(path: String, value: String) = sendFile(path, value.toByteArray(Charsets.US_ASCII))

    fun boxSettings(json: String) = Wire.message(MsgType.BOX_SETTINGS, json.toByteArray(Charsets.UTF_8))

    /** Single touch. x/y in 0..1, sent as 0..10000. action: 14 down, 15 move, 16 up. */
    fun touch(action: Int, x: Float, y: Float): ByteArray {
        val xi = (x.coerceIn(0f, 1f) * 10000).toInt()
        val yi = (y.coerceIn(0f, 1f) * 10000).toInt()
        return Wire.message(MsgType.TOUCH, le(16).putInt(action).putInt(xi).putInt(yi).putInt(0).array())
    }

    object TouchAction { const val DOWN = 14; const val MOVE = 15; const val UP = 16 }
    object MultiAction { const val UP = 0; const val DOWN = 1; const val MOVE = 2 }

    /** MULTI_TOUCH: per pointer x f32 (0..1), y f32, action u32, id u32. */
    fun multiTouch(xs: FloatArray, ys: FloatArray, actions: IntArray, ids: IntArray): ByteArray {
        val n = xs.size
        val b = le(16 * n)
        for (i in 0 until n) b.putFloat(xs[i].coerceIn(0f, 1f)).putFloat(ys[i].coerceIn(0f, 1f)).putInt(actions[i]).putInt(ids[i])
        return Wire.message(MsgType.MULTI_TOUCH, b.array())
    }

    /** Microphone PCM: decodeType | volume f32 | audioType 3 | S16LE. */
    fun micAudio(pcm: ByteArray, off: Int, len: Int, decodeType: Int = 5): ByteArray {
        val b = le(12 + len)
        b.putInt(decodeType).putFloat(0f).putInt(3).put(pcm, off, len)
        return Wire.message(MsgType.AUDIO, b.array())
    }

    fun disconnectPhone() = Wire.message(MsgType.DISCONNECT_PHONE)
    fun closeDongle() = Wire.message(MsgType.CLOSE_DONGLE)
}

/** Paths known to be accepted by SEND_FILE (docs/protokoll.md, section 4). */
object DongleFile {
    const val DPI = "/tmp/screen_dpi"
    const val NIGHT_MODE = "/tmp/night_mode"
    const val HAND_DRIVE = "/tmp/hand_drive_mode"
    const val CHARGE_MODE = "/tmp/charge_mode"
    const val BOX_NAME = "/etc/box_name"
    const val ANDROID_WORK_MODE = "/etc/android_work_mode"
}

/** Minimal JSON writer (protocol module has no JSON dependency). */
object Json {
    fun obj(vararg pairs: Pair<String, Any?>): String = pairs.filter { it.second != null }
        .joinToString(",", "{", "}") { (k, v) -> quote(k) + ":" + value(v) }

    private fun value(v: Any?): String = when (v) {
        null -> "null"
        is String -> quote(v)
        is Boolean, is Int, is Long -> v.toString()
        is Float, is Double -> v.toString()
        else -> quote(v.toString())
    }

    fun quote(s: String): String {
        val sb = StringBuilder("\"")
        for (c in s) when {
            c == '"' -> sb.append("\\\"")
            c == '\\' -> sb.append("\\\\")
            c == '\n' -> sb.append("\\n")
            c < ' ' -> sb.append("\\u%04x".format(c.code))
            else -> sb.append(c)
        }
        return sb.append('"').toString()
    }

    /** Tiny extractor for flat JSON objects as sent by the dongle (BoxSettings). */
    fun flat(json: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val re = Regex("\"([^\"]+)\"\\s*:\\s*(\"((?:[^\"\\\\]|\\\\.)*)\"|[-0-9.eE+]+|true|false|null)")
        for (m in re.findAll(json)) {
            out[m.groupValues[1]] = if (m.groupValues[2].startsWith("\"")) m.groupValues[3] else m.groupValues[2]
        }
        return out
    }
}
