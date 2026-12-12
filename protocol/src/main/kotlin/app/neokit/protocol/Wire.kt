package app.neokit.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Wire format of the Carlinkit CPC200 USB link (see docs/protokoll.md, section 2).
 * Every message: 16-byte header (little endian) + payload.
 *   magic 0x55AA55AA | payload length | type | type XOR 0xFFFFFFFF
 */
object Wire {
    const val MAGIC = 0x55AA55AA.toInt()
    const val HEADER_SIZE = 16

    /** Largest payload we accept; anything bigger is treated as a framing error. */
    const val MAX_PAYLOAD = 2 * 1024 * 1024

    const val USB_VENDOR = 0x1314
    val USB_PRODUCTS = intArrayOf(0x1520, 0x1521)

    fun header(type: Int, length: Int): ByteArray {
        val b = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(MAGIC).putInt(length).putInt(type).putInt(type.inv())
        return b.array()
    }

    fun message(type: Int, payload: ByteArray = EMPTY): ByteArray {
        val out = ByteArray(HEADER_SIZE + payload.size)
        System.arraycopy(header(type, payload.size), 0, out, 0, HEADER_SIZE)
        System.arraycopy(payload, 0, out, HEADER_SIZE, payload.size)
        return out
    }

    /** Returns payload length if [buf] at [off] holds a valid header for [type] check, else -1. */
    fun checkHeader(buf: ByteArray, off: Int): HeaderInfo? {
        if (buf.size - off < HEADER_SIZE) return null
        val b = ByteBuffer.wrap(buf, off, HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        val magic = b.int
        val len = b.int
        val type = b.int
        val check = b.int
        if (magic != MAGIC || check != type.inv() || len < 0 || len > MAX_PAYLOAD) return null
        return HeaderInfo(type, len)
    }

    data class HeaderInfo(val type: Int, val length: Int)

    val EMPTY = ByteArray(0)
}

/** Message types. Source per entry in docs/protokoll.md. */
object MsgType {
    const val OPEN = 0x01
    const val PLUGGED = 0x02
    const val PHASE = 0x03
    const val UNPLUGGED = 0x04
    const val TOUCH = 0x05
    const val VIDEO = 0x06
    const val AUDIO = 0x07
    const val COMMAND = 0x08
    const val LOGO_TYPE = 0x09
    const val BT_ADDRESS = 0x0A
    const val BT_PIN = 0x0C
    const val BT_DEVICE_NAME = 0x0D
    const val WIFI_DEVICE_NAME = 0x0E
    const val DISCONNECT_PHONE = 0x0F
    const val BT_PAIRED_LIST = 0x12
    const val MANUFACTURER_INFO = 0x14
    const val CLOSE_DONGLE = 0x15
    const val MULTI_TOUCH = 0x17
    const val HICAR_LINK = 0x18
    const val BOX_SETTINGS = 0x19
    const val MEDIA_DATA = 0x2A
    const val SEND_FILE = 0x99
    const val HEARTBEAT = 0xAA
    const val SOFTWARE_VERSION = 0xCC

    private val names = mapOf(
        OPEN to "Open", PLUGGED to "Plugged", PHASE to "Phase", UNPLUGGED to "Unplugged",
        TOUCH to "Touch", VIDEO to "Video", AUDIO to "Audio", COMMAND to "Command",
        LOGO_TYPE to "LogoType", BT_ADDRESS to "BtAddress", BT_PIN to "BtPin",
        BT_DEVICE_NAME to "BtDeviceName", WIFI_DEVICE_NAME to "WifiDeviceName",
        DISCONNECT_PHONE to "DisconnectPhone", BT_PAIRED_LIST to "BtPairedList",
        MANUFACTURER_INFO to "ManufacturerInfo", CLOSE_DONGLE to "CloseDongle",
        MULTI_TOUCH to "MultiTouch", HICAR_LINK to "HiCarLink", BOX_SETTINGS to "BoxSettings",
        MEDIA_DATA to "MediaData", SEND_FILE to "SendFile", HEARTBEAT to "Heartbeat",
        SOFTWARE_VERSION to "SoftwareVersion",
    )

    fun name(type: Int): String = names[type] ?: "type0x" + type.toString(16)
}

/** Command codes carried as u32 in a COMMAND message (both directions). */
object Cmd {
    const val START_RECORD_AUDIO = 1
    const val STOP_RECORD_AUDIO = 2
    const val REQUEST_HOST_UI = 3
    const val SIRI = 5
    const val MIC_CAR = 7
    const val FRAME = 12
    const val MIC_BOX = 15
    const val NIGHT_ON = 16
    const val NIGHT_OFF = 17
    const val AUDIO_TRANSFER_ON = 22
    const val AUDIO_TRANSFER_OFF = 23
    const val WIFI_24G = 24
    const val WIFI_5G = 25
    const val LEFT = 100
    const val RIGHT = 101
    const val SELECT_DOWN = 104
    const val SELECT_UP = 105
    const val BACK = 106
    const val UP = 113
    const val DOWN = 114
    const val HOME = 200
    const val PLAY = 201
    const val PAUSE = 202
    const val PLAY_PAUSE = 203
    const val NEXT = 204
    const val PREV = 205
    const val ACCEPT_CALL = 300
    const val REJECT_CALL = 301
    const val REQUEST_VIDEO_FOCUS = 500
    const val RELEASE_VIDEO_FOCUS = 501
    const val WIFI_ENABLE = 1000
    const val AUTO_CONNECT_ENABLE = 1001
    const val WIFI_CONNECT = 1002
    const val SCANNING_DEVICE = 1003
    const val DEVICE_FOUND = 1004
    const val DEVICE_NOT_FOUND = 1005
    const val CONNECT_DEVICE_FAILED = 1006
    const val BT_CONNECTED = 1007
    const val BT_DISCONNECTED = 1008
    const val WIFI_CONNECTED = 1009
    const val WIFI_DISCONNECTED = 1010
    const val BT_PAIR_START = 1011
    const val WIFI_PAIR = 1012

    private val names = mapOf(
        1 to "startRecordAudio", 2 to "stopRecordAudio", 3 to "requestHostUI", 5 to "siri",
        7 to "micCar", 12 to "frame", 15 to "micBox", 16 to "nightOn", 17 to "nightOff",
        22 to "audioTransferOn", 23 to "audioTransferOff", 24 to "wifi24g", 25 to "wifi5g",
        100 to "left", 101 to "right", 104 to "selectDown", 105 to "selectUp", 106 to "back",
        113 to "up", 114 to "down", 200 to "home", 201 to "play", 202 to "pause",
        203 to "playPause", 204 to "next", 205 to "prev", 300 to "acceptCall", 301 to "rejectCall",
        500 to "requestVideoFocus", 501 to "releaseVideoFocus", 502 to "cmd502(unknown)",
        1000 to "wifiEnable", 1001 to "autoConnectEnable", 1002 to "wifiConnect",
        1003 to "scanningDevice", 1004 to "deviceFound", 1005 to "deviceNotFound",
        1006 to "connectDeviceFailed", 1007 to "btConnected", 1008 to "btDisconnected",
        1009 to "wifiConnected", 1010 to "wifiDisconnected", 1011 to "btPairStart", 1012 to "wifiPair",
    )

    fun name(code: Int): String = names[code] ?: "cmd$code"
}

/** Phone type in PLUGGED. */
object PhoneType {
    const val ANDROID_MIRROR = 1
    const val CARPLAY = 3
    const val IPHONE_MIRROR = 4
    const val ANDROID_AUTO = 5
    const val HICAR = 6

    fun name(t: Int) = when (t) {
        ANDROID_MIRROR -> "AndroidMirror"; CARPLAY -> "CarPlay"; IPHONE_MIRROR -> "iPhoneMirror"
        ANDROID_AUTO -> "AndroidAuto"; HICAR -> "HiCar"; else -> "phone$t"
    }
}

/** One-byte audio commands inside AUDIO messages. */
object AudioCmd {
    const val OUTPUT_START = 1
    const val OUTPUT_STOP = 2
    const val INPUT_CONFIG = 3
    const val PHONECALL_START = 4
    const val PHONECALL_STOP = 5
    const val NAVI_START = 6
    const val NAVI_STOP = 7
    const val SIRI_START = 8
    const val SIRI_STOP = 9
    const val MEDIA_START = 10
    const val MEDIA_STOP = 11
    const val ALERT_START = 12
    const val ALERT_STOP = 13

    fun name(c: Int) = when (c) {
        1 -> "outputStart"; 2 -> "outputStop"; 3 -> "inputConfig"; 4 -> "phonecallStart"
        5 -> "phonecallStop"; 6 -> "naviStart"; 7 -> "naviStop"; 8 -> "siriStart"; 9 -> "siriStop"
        10 -> "mediaStart"; 11 -> "mediaStop"; 12 -> "alertStart"; 13 -> "alertStop"; else -> "audioCmd$c"
    }
}

/** decodeType -> PCM format (S16LE). */
data class PcmFormat(val sampleRate: Int, val channels: Int) {
    companion object {
        fun of(decodeType: Int): PcmFormat? = when (decodeType) {
            1, 2 -> PcmFormat(44100, 2)
            3 -> PcmFormat(8000, 1)
            4 -> PcmFormat(48000, 2)
            5 -> PcmFormat(16000, 1)
            6 -> PcmFormat(24000, 1)
            7 -> PcmFormat(16000, 2)
            else -> null
        }

        fun decodeTypeOf(rate: Int, channels: Int): Int = when {
            rate == 48000 && channels == 2 -> 4
            rate == 44100 && channels == 2 -> 2
            rate == 16000 && channels == 1 -> 5
            rate == 16000 && channels == 2 -> 7
            rate == 8000 && channels == 1 -> 3
            rate == 24000 && channels == 1 -> 6
            else -> 5
        }
    }
}
