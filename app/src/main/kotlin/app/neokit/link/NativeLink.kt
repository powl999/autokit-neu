package app.neokit.link

import android.view.Surface
import java.nio.ByteBuffer

/** JNI surface of libneokit.so (native/src/jni.cpp). Callbacks arrive on native threads. */
object NativeLink {
    interface Listener {
        fun onControl(type: Int, payload: ByteArray)
        fun onEvent(ev: Int, a: Long, b: Long, s: String?)
    }

    const val KIND_USB = 0
    const val KIND_STREAM = 1

    // events (native/src/common.h)
    const val EV_LINK_ERROR = 1
    const val EV_FIRST_MESSAGE = 2
    const val EV_FIRST_VIDEO = 3
    const val EV_FIRST_FRAME_RENDERED = 4
    const val EV_VIDEO_SIZE = 5
    const val EV_DECODER_ERROR = 6
    const val EV_DECODER_NAME = 7
    const val EV_AUDIO_ROLE = 8
    const val EV_NEED_KEYFRAME = 9
    const val EV_AUDIO_SINK = 10
    const val EV_VIDEO_RESUMED = 11

    @Volatile var listener: Listener? = null

    val loaded: Boolean = try {
        System.loadLibrary("neokit"); true
    } catch (t: Throwable) {
        false
    }

    @JvmStatic external fun nativeStart(fd: Int, epIn: Int, epOut: Int, kind: Int, heartbeatMs: Int): Boolean
    @JvmStatic external fun nativeStop()
    @JvmStatic external fun nativeSend(msg: ByteArray, off: Int, len: Int): Boolean
    @JvmStatic external fun nativeSendMic(buf: ByteBuffer, len: Int, decodeType: Int): Boolean
    @JvmStatic external fun nativeSetSurface(surface: Surface?)
    @JvmStatic external fun nativeConfigureVideo(decoderName: String?, lowLatency: Boolean)
    @JvmStatic external fun nativeSetAudio(gains: FloatArray, duck: Float, followDongle: Boolean, prebufferMs: Int, forceJava: Boolean)
    @JvmStatic external fun nativeAudioRead(role: Int, buf: ByteBuffer, maxFrames: Int): Int
    @JvmStatic external fun nativeStats(out: LongArray)
    @JvmStatic external fun nativeResetStats()

    fun send(msg: ByteArray) = loaded && nativeSend(msg, 0, msg.size)

    @JvmStatic fun onControl(type: Int, payload: ByteArray) { listener?.onControl(type, payload) }
    @JvmStatic fun onEvent(ev: Int, a: Long, b: Long, s: String?) { listener?.onEvent(ev, a, b, s) }
}

/** Indexes into nativeStats() (order = enum Stat in common.h). */
object Stat {
    const val RX_BYTES = 0; const val RX_MSGS = 1; const val TX_BYTES = 2; const val TX_MSGS = 3
    const val RESYNCS = 4; const val USB_ERRORS = 5
    const val VIDEO_IN = 6; const val VIDEO_DECODED = 7; const val VIDEO_DROPPED = 8; const val VIDEO_BYTES = 9
    const val DECODE_LAT_US_AVG = 10; const val DECODE_LAT_US_MAX = 11
    const val VIDEO_W = 12; const val VIDEO_H = 13; const val DECODER_ERRORS = 14; const val KEYFRAME_REQ = 15
    const val FPS_X100 = 16
    const val AUDIO_BYTES = 17; const val AUDIO_UNDERRUNS = 18; const val AUDIO_STREAMS = 19; const val AUDIO_DROPPED = 20
    const val MIC_BYTES = 21; const val LAST_RX_MS_AGO = 22; const val DECODE_BUSY_PCT = 23; const val AUDIO_LAT_MS = 24
    const val COUNT = 25
}
