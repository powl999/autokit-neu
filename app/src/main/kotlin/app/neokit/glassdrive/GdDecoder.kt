package app.neokit.glassdrive

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.SystemClock
import android.view.Surface
import app.neokit.core.AppLog
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Hardware H.264 decoder straight into the page's Surface. Frames are shown as soon as they are
 * decoded (no presentation-time pacing: lowest latency). Reports per frame: decode time, and for
 * frames that answer a touch the touch-to-picture latency (via [onShown]).
 */
class GdDecoder(
    private val surface: Surface,
    private val width: Int,
    private val height: Int,
    fps: Int,
    preferredName: String,
    private val onShown: (ptsUs: Long, ack: Int, decodeMs: Double) -> Unit,
) {
    private val codec: MediaCodec
    val name: String
    var lowLatency = false; private set
    @Volatile private var running = true
    private val queuedAt = ConcurrentHashMap<Long, Long>()
    private val acks = ConcurrentHashMap<Long, Int>()
    @Volatile var errors = 0; private set

    init {
        val mime = MediaFormat.MIMETYPE_VIDEO_AVC
        codec = if (preferredName.isNotEmpty()) runCatching { MediaCodec.createByCodecName(preferredName) }.getOrElse { MediaCodec.createDecoderByType(mime) }
        else MediaCodec.createDecoderByType(mime)
        name = codec.name
        val f = MediaFormat.createVideoFormat(mime, width, height).apply {
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            setInteger(MediaFormat.KEY_OPERATING_RATE, fps * 2)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, width * height)
            // MediaTek/Qualcomm/Unisoc vendor switches for "show frames without reordering delay"
            setInteger("vendor.low-latency.enable", 1)
            setInteger("vdec-lowlatency", 1)
        }
        if (Build.VERSION.SDK_INT >= 30) {
            val caps = runCatching { codec.codecInfo.getCapabilitiesForType(mime) }.getOrNull()
            lowLatency = caps?.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency) == true
            if (lowLatency) f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        }
        codec.configure(f, surface, null, 0)
        codec.start()
        thread(name = "gd-decode-out", isDaemon = true) { outputLoop() }
        AppLog.i("gd", "decoder $name ${width}x$height lowLatency=$lowLatency")
    }

    /** Queues one access unit (or the codec config). Returns false if no input buffer was free in time. */
    fun queue(data: ByteArray, off: Int, len: Int, ptsUs: Long, config: Boolean, ack: Int): Boolean {
        if (!running) return false
        return try {
            val i = codec.dequeueInputBuffer(20_000)
            if (i < 0) return false
            val buf = codec.getInputBuffer(i) ?: return false
            buf.clear()
            if (len > buf.capacity()) { codec.queueInputBuffer(i, 0, 0, ptsUs, 0); errors++; return false }
            buf.put(data, off, len)
            if (!config) { queuedAt[ptsUs] = SystemClock.elapsedRealtimeNanos(); if (ack != 0) acks[ptsUs] = ack }
            codec.queueInputBuffer(i, 0, len, ptsUs, if (config) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0)
            true
        } catch (e: Exception) {
            errors++
            if (running) AppLog.w("gd", "decoder input", e)
            false
        }
    }

    private fun outputLoop() {
        val info = MediaCodec.BufferInfo()
        while (running) {
            try {
                val i = codec.dequeueOutputBuffer(info, 50_000)
                if (i < 0) continue
                codec.releaseOutputBuffer(i, info.size > 0)
                val q = queuedAt.remove(info.presentationTimeUs)
                val ack = acks.remove(info.presentationTimeUs) ?: 0
                val ms = if (q != null) (SystemClock.elapsedRealtimeNanos() - q) / 1e6 else Double.NaN
                onShown(info.presentationTimeUs, ack, ms)
                if (queuedAt.size > 120) queuedAt.clear()   // frames the codec dropped
                if (acks.size > 60) acks.clear()
            } catch (e: Exception) {
                if (running) { errors++; AppLog.w("gd", "decoder output", e); SystemClock.sleep(20) }
            }
        }
    }

    fun release() {
        running = false
        runCatching { codec.stop() }
        runCatching { codec.release() }
    }

    companion object {
        /** Hardware AVC decoders of this device, best first. */
        fun hardwareDecoders(): List<String> = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { !it.isEncoder && it.supportedTypes.any { t -> t.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) } }
            .filter { if (Build.VERSION.SDK_INT >= 29) it.isHardwareAccelerated else !it.name.startsWith("OMX.google") && !it.name.startsWith("c2.android") }
            .map { it.name }
    }
}
