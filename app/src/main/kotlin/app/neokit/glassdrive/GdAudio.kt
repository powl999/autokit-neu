package app.neokit.glassdrive

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import app.neokit.core.AppLog
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * The phone's music, sent over the GlassDrive link (CONTROL t=audio, then AUDIO frames of 16-bit
 * PCM). Plays through its own thread so a slow AudioTrack never holds up the video reader; a
 * backlog over ~0.4 s is dropped. Takes audio focus, so the radio's own source pauses.
 */
class GdAudio(private val ctx: Context) {
    private val queue = ArrayBlockingQueue<ByteArray>(24)
    @Volatile private var running = false
    private var thread: Thread? = null
    private var focus: AudioFocusRequest? = null

    fun start(rate: Int, ch: Int) {
        stop()
        val mask = if (ch == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val min = AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT)
        val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        val track = runCatching {
            AudioTrack.Builder().setAudioAttributes(attrs)
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(mask).build())
                .setBufferSizeInBytes(maxOf(min * 2, rate * ch * 2 / 10)).setTransferMode(AudioTrack.MODE_STREAM).build()
        }.onFailure { AppLog.w("gd", "audio track: $it") }.getOrNull() ?: return
        val am = ctx.getSystemService(AudioManager::class.java)
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attrs).build().also { am.requestAudioFocus(it) }
        queue.clear()
        running = true
        thread = Thread({
            track.play()
            try {
                while (running) {
                    val b = queue.poll(200, TimeUnit.MILLISECONDS) ?: continue
                    track.write(b, Audio.HEADER, b.size - Audio.HEADER)
                }
            } finally {
                runCatching { track.pause(); track.flush() }; track.release()
            }
        }, "gd-audio").apply { isDaemon = true; priority = Thread.MAX_PRIORITY; start() }
        AppLog.i("gd", "audio from phone: $rate Hz, $ch ch")
    }

    /** One AUDIO frame payload ([pts][pcm]). Called on the reader thread: never blocks. */
    fun frame(payload: ByteArray) {
        if (!running || payload.size <= Audio.HEADER) return
        if (!queue.offer(payload)) { queue.clear(); queue.offer(payload) }
    }

    fun stop() {
        if (!running && thread == null) return
        running = false
        thread?.let { runCatching { it.join(500) } }; thread = null
        queue.clear()
        focus?.let { ctx.getSystemService(AudioManager::class.java).abandonAudioFocusRequest(it) }; focus = null
        AppLog.i("gd", "audio from phone ended")
    }
}
