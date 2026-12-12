package app.neokit.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import app.neokit.core.AppLog
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Radio microphone -> dongle. 16 kHz mono S16 (decodeType 5) in 20 ms chunks.
 * VOICE_COMMUNICATION source + platform AEC/NS/AGC when the radio offers them.
 */
class MicCapture(
    private val sink: (ByteBuffer, Int) -> Unit,
    private val onLevel: (Float) -> Unit,
) {
    data class Options(val aec: Boolean, val ns: Boolean, val agc: Boolean, val gain: Float, val sampleRate: Int = 16000)

    @Volatile private var running = false
    private var thread: Thread? = null
    var effects = ""
        private set

    val isRunning get() = running

    @SuppressLint("MissingPermission")
    fun start(o: Options): Boolean {
        if (running) return true
        val rate = o.sampleRate
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) { AppLog.w("mic", "unsupported format $rate"); return false }
        val chunk = rate / 50 * 2  // 20 ms
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, chunk * 4))
        } catch (e: Exception) {
            AppLog.w("mic", "AudioRecord failed", e); return false
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); AppLog.w("mic", "AudioRecord not initialized (permission?)"); return false }
        val fx = ArrayList<String>()
        val session = rec.audioSessionId
        val aec = if (o.aec && AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(session)?.also { it.enabled = true; fx += "AEC" } else null
        val ns = if (o.ns && NoiseSuppressor.isAvailable()) NoiseSuppressor.create(session)?.also { it.enabled = true; fx += "NS" } else null
        val agc = if (o.agc && AutomaticGainControl.isAvailable()) AutomaticGainControl.create(session)?.also { it.enabled = true; fx += "AGC" } else null
        effects = if (fx.isEmpty()) "—" else fx.joinToString("+")
        running = true
        thread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val buf = ByteBuffer.allocateDirect(chunk).order(ByteOrder.LITTLE_ENDIAN)
            val sb = buf.asShortBuffer()
            var levelAt = 0L
            try {
                rec.startRecording()
                AppLog.i("mic", "recording $rate Hz, effects=$effects")
                while (running) {
                    buf.clear()
                    val n = rec.read(buf, chunk)
                    if (n <= 0) { if (n < 0) AppLog.w("mic", "read error $n"); continue }
                    // software gain + level (RMS) without allocations
                    var sum = 0.0
                    val samples = n / 2
                    for (i in 0 until samples) {
                        var v = sb.get(i) * o.gain
                        if (v > 32767f) v = 32767f else if (v < -32768f) v = -32768f
                        if (o.gain != 1f) sb.put(i, v.toInt().toShort())
                        sum += v * v
                    }
                    sink(buf, n)
                    val now = System.nanoTime()
                    if (now - levelAt > 100_000_000L) {
                        levelAt = now
                        onLevel((sqrt(sum / maxOf(1, samples)) / 32768.0).toFloat())
                    }
                }
            } catch (e: Exception) {
                AppLog.w("mic", "capture stopped", e)
            } finally {
                runCatching { rec.stop() }
                rec.release()
                aec?.release(); ns?.release(); agc?.release()
                onLevel(0f)
                AppLog.i("mic", "stopped")
            }
        }, "mic").apply { start() }
        return true
    }

    fun stop() {
        running = false
        thread?.join(500)
        thread = null
    }

    companion object {
        fun effectsAvailable(): String = listOfNotNull(
            if (AcousticEchoCanceler.isAvailable()) "AEC" else null,
            if (NoiseSuppressor.isAvailable()) "NS" else null,
            if (AutomaticGainControl.isAvailable()) "AGC" else null,
        ).joinToString("+").ifEmpty { "—" }
    }
}
