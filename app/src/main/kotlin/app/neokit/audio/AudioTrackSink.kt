package app.neokit.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.Process
import app.neokit.core.AppLog
import app.neokit.link.NativeLink
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Fallback output for one audio role when AAudio is not used (API < 28 or open failure):
 * pulls rendered PCM from the native ring (gain/ducking already applied) into a low-latency AudioTrack.
 */
class AudioTrackSink(private val role: Int, private val rate: Int, private val channels: Int) {
    @Volatile private var running = false
    private var thread: Thread? = null

    fun start() {
        running = true
        thread = Thread({ loop() }, "audio-$role").apply { start() }
    }

    fun stop() {
        running = false
        thread?.join(300)
    }

    private fun loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val (usage, content) = when (role) {
            1 -> AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE to AudioAttributes.CONTENT_TYPE_SPEECH
            2 -> AudioAttributes.USAGE_ASSISTANT to AudioAttributes.CONTENT_TYPE_SPEECH
            3 -> AudioAttributes.USAGE_VOICE_COMMUNICATION to AudioAttributes.CONTENT_TYPE_SPEECH
            4 -> AudioAttributes.USAGE_NOTIFICATION_RINGTONE to AudioAttributes.CONTENT_TYPE_SONIFICATION
            else -> AudioAttributes.USAGE_MEDIA to AudioAttributes.CONTENT_TYPE_MUSIC
        }
        val chMask = if (channels == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        val minBuf = AudioTrack.getMinBufferSize(rate, chMask, AudioFormat.ENCODING_PCM_16BIT)
        val frames = rate / 100  // 10 ms per write
        val bytes = frames * channels * 2
        val track = try {
            val b = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(usage).setContentType(content).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(chMask).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(maxOf(minBuf, bytes * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
            if (Build.VERSION.SDK_INT >= 26) b.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            b.build()
        } catch (e: Exception) {
            AppLog.e("audio", "AudioTrack role $role failed", e)
            return
        }
        val buf = ByteBuffer.allocateDirect(bytes).order(ByteOrder.LITTLE_ENDIAN)
        track.play()
        AppLog.i("audio", "AudioTrack role $role $rate Hz x$channels")
        try {
            while (running) {
                val n = NativeLink.nativeAudioRead(role, buf, frames)
                if (n < 0) break  // native closed this role
                if (n == 0) { Thread.sleep(5); continue }
                buf.position(0).limit(n * channels * 2)
                track.write(buf, n * channels * 2, AudioTrack.WRITE_BLOCKING)
            }
        } catch (e: Exception) {
            AppLog.w("audio", "AudioTrack loop ended", e)
        } finally {
            runCatching { track.stop() }
            track.release()
        }
    }
}
