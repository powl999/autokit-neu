package app.neokit.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.io.ByteArrayOutputStream

/** Settings "Test": record 3 s with the configured options, then play it back on the radio. */
class MicTest(private val opts: MicCapture.Options, private val onLevel: (Float) -> Unit, private val onDone: (String) -> Unit) {
    fun run() {
        val out = ByteArrayOutputStream()
        val tmp = ByteArray(4096)
        val cap = MicCapture({ buf, n -> synchronized(out) { buf.position(0); buf.get(tmp, 0, n); out.write(tmp, 0, n) } }, onLevel)
        if (!cap.start(opts)) { onDone("fail"); return }
        Thread {
            Thread.sleep(3000)
            cap.stop()
            val pcm = synchronized(out) { out.toByteArray() }
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(opts.sampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(maxOf(pcm.size, 4096)).setTransferMode(AudioTrack.MODE_STATIC).build()
            track.write(pcm, 0, pcm.size)
            track.play()
            Thread.sleep(pcm.size * 1000L / (opts.sampleRate * 2) + 200)
            track.release()
            onDone(cap.effects)
        }.start()
    }
}
