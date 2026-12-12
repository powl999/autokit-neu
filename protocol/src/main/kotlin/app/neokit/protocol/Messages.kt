package app.neokit.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Decoded message from the dongle. Video/audio carry only their metadata here (bulk stays native). */
sealed class DongleMessage {
    abstract val type: Int

    data class Opened(val width: Int, val height: Int, val fps: Int, val format: Int,
                      val packetMax: Int, val boxVersion: Int, val phoneMode: Int) : DongleMessage() {
        override val type get() = MsgType.OPEN
    }
    data class Plugged(val phoneType: Int, val wifi: Int?) : DongleMessage() {
        override val type get() = MsgType.PLUGGED
    }
    data class Phase(val value: Int) : DongleMessage() { override val type get() = MsgType.PHASE }
    object Unplugged : DongleMessage() {
        override val type get() = MsgType.UNPLUGGED
        override fun toString() = "Unplugged"
    }
    data class Command(val code: Int) : DongleMessage() { override val type get() = MsgType.COMMAND }
    data class Video(val width: Int, val height: Int, val flags: Int, val dataLength: Int) : DongleMessage() {
        override val type get() = MsgType.VIDEO
    }
    /** [command] set for 1-byte bodies, [volumeDuration] for 4-byte bodies, else [pcmBytes] > 0. */
    data class Audio(val decodeType: Int, val volume: Float, val audioType: Int,
                     val command: Int?, val volumeDuration: Float?, val pcmBytes: Int) : DongleMessage() {
        override val type get() = MsgType.AUDIO
    }
    data class Text(override val type: Int, val text: String) : DongleMessage()
    data class ManufacturerInfo(val a: Int, val b: Int) : DongleMessage() {
        override val type get() = MsgType.MANUFACTURER_INFO
    }
    data class MediaData(val mediaType: Int, val json: String?, val imageBytes: Int) : DongleMessage() {
        override val type get() = MsgType.MEDIA_DATA
    }
    data class Unknown(override val type: Int, val payload: ByteArray) : DongleMessage() {
        override fun equals(other: Any?) = other is Unknown && other.type == type && other.payload.contentEquals(payload)
        override fun hashCode() = type * 31 + payload.contentHashCode()
    }

    companion object {
        private val TEXT_TYPES = setOf(
            MsgType.SOFTWARE_VERSION, MsgType.BT_ADDRESS, MsgType.BT_PIN, MsgType.BT_DEVICE_NAME,
            MsgType.WIFI_DEVICE_NAME, MsgType.BT_PAIRED_LIST, MsgType.BOX_SETTINGS, MsgType.HICAR_LINK,
        )

        fun parse(type: Int, p: ByteArray, off: Int = 0, len: Int = p.size - off): DongleMessage {
            val b = ByteBuffer.wrap(p, off, len).order(ByteOrder.LITTLE_ENDIAN)
            return try {
                when (type) {
                    MsgType.OPEN -> if (len >= 28) Opened(b.int, b.int, b.int, b.int, b.int, b.int, b.int)
                        else Unknown(type, p.copyOfRange(off, off + len))
                    MsgType.PLUGGED -> Plugged(b.int, if (len >= 8) b.int else null)
                    MsgType.PHASE -> Phase(if (len >= 4) b.int else -1)
                    MsgType.UNPLUGGED -> Unplugged
                    MsgType.COMMAND -> Command(if (len >= 4) b.int else -1)
                    MsgType.VIDEO -> Video(b.int, b.int, b.int, len - 20)
                    MsgType.AUDIO -> {
                        val decodeType = b.int
                        val volume = b.float
                        val audioType = b.int
                        val body = len - 12
                        when (body) {
                            1 -> Audio(decodeType, volume, audioType, b.get().toInt() and 0xFF, null, 0)
                            4 -> Audio(decodeType, volume, audioType, null, b.float, 0)
                            else -> Audio(decodeType, volume, audioType, null, null, body)
                        }
                    }
                    MsgType.MANUFACTURER_INFO -> ManufacturerInfo(b.int, if (len >= 8) b.int else 0)
                    MsgType.MEDIA_DATA -> {
                        val mt = b.int
                        if (mt == 1) MediaData(mt, String(p, off + 4, maxOf(0, len - 4), Charsets.UTF_8).trimEnd('\u0000'), 0)
                        else MediaData(mt, null, len - 4)
                    }
                    in TEXT_TYPES -> Text(type, String(p, off, len, Charsets.UTF_8).trimEnd('\u0000'))
                    else -> Unknown(type, p.copyOfRange(off, off + len))
                }
            } catch (e: java.nio.BufferUnderflowException) {
                Unknown(type, p.copyOfRange(off, off + len))
            }
        }
    }
}

/** Human readable one-liner for logs. */
fun DongleMessage.describe(): String = when (this) {
    is DongleMessage.Command -> "Command ${Cmd.name(code)} ($code)"
    is DongleMessage.Plugged -> "Plugged ${PhoneType.name(phoneType)}" + (wifi?.let { " wifi=$it" } ?: "")
    is DongleMessage.Audio -> when {
        command != null -> "Audio cmd=${AudioCmd.name(command)} audioType=$audioType decode=$decodeType vol=$volume"
        volumeDuration != null -> "Audio volume=$volume duration=$volumeDuration audioType=$audioType"
        else -> "Audio pcm=$pcmBytes decode=$decodeType audioType=$audioType"
    }
    is DongleMessage.Text -> "${MsgType.name(type)} \"${text.replace('\n', '|').take(200)}\""
    is DongleMessage.Unknown -> "${MsgType.name(type)} len=${payload.size} ${payload.take(32).joinToString("") { "%02x".format(it) }}"
    else -> toString()
}
