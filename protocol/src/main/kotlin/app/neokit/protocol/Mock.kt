package app.neokit.protocol

import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/** .nkcap capture written by tools/pc/neokit_pc.py: "NKCAP1\n" then [u8 dir][u32 ms][u32 len][message]. */
object Capture {
    const val FROM_DONGLE = 0
    const val TO_DONGLE = 1

    data class Record(val dir: Int, val ms: Int, val message: ByteArray)

    fun read(input: InputStream): Sequence<Record> = sequence {
        val d = DataInputStream(input.buffered())
        val magic = ByteArray(7)
        d.readFully(magic)
        require(String(magic) == "NKCAP1\n") { "not an nkcap file" }
        val hdr = ByteArray(9)
        while (true) {
            try { d.readFully(hdr) } catch (e: EOFException) { break }
            val b = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
            val dir = b.get().toInt()
            val ms = b.int
            val len = b.int
            val m = ByteArray(len)
            try { d.readFully(m) } catch (e: EOFException) { break }
            yield(Record(dir, ms, m))
        }
    }
}

/** Splits an Annex-B H.264 stream into access units (one coded picture each, SPS/PPS/SEI glued to the next slice). */
object H264 {
    fun nalUnits(data: ByteArray): List<IntRange> {
        val starts = ArrayList<Int>()
        var i = 0
        while (i + 3 < data.size) {
            if (data[i] == 0.toByte() && data[i + 1] == 0.toByte() &&
                (data[i + 2] == 1.toByte() || (data[i + 2] == 0.toByte() && data[i + 3] == 1.toByte()))) {
                starts += i
                i += if (data[i + 2] == 1.toByte()) 3 else 4
            } else i++
        }
        return starts.mapIndexed { k, s -> s until (if (k + 1 < starts.size) starts[k + 1] else data.size) }
    }

    fun nalType(data: ByteArray, range: IntRange): Int {
        var p = range.first
        while (data[p] == 0.toByte()) p++
        return data[p + 1].toInt() and 0x1F
    }

    /** first_mb_in_slice == 0 <=> first bit of the slice header's ue(v) is 1. */
    private fun firstSliceOfPicture(data: ByteArray, range: IntRange): Boolean {
        var p = range.first
        while (data[p] == 0.toByte()) p++
        return p + 2 <= range.last && (data[p + 2].toInt() and 0x80) != 0
    }

    fun accessUnits(data: ByteArray): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        var auStart = -1
        var hasSlice = false
        for (r in nalUnits(data)) {
            val t = nalType(data, r)
            val isSlice = t == 1 || t == 5
            val startsNew = (t == 7 || t == 8 || t == 6 || t == 9 || (isSlice && firstSliceOfPicture(data, r))) && hasSlice
            if (auStart < 0) auStart = r.first
            if (startsNew) {
                out += data.copyOfRange(auStart, r.first)
                auStart = r.first
                hasSlice = false
            }
            if (isSlice) hasSlice = true
        }
        if (auStart >= 0 && hasSlice) out += data.copyOfRange(auStart, data.size)
        return out
    }

    fun isKeyFrame(au: ByteArray): Boolean = nalUnits(au).any { nalType(au, it) == 5 }
}

/**
 * Dongle simulator. Speaks the dongle side of the protocol on a byte stream pair, so the app
 * (or a unit test) can run without hardware. Behaviour mirrors the real start-up order recorded
 * from firmware 2025.10.15 (docs/protokoll.md 5.2), timings shortened.
 */
class MockDongle(
    private val toHost: OutputStream,
    private val video: List<ByteArray>,
    private val videoWidth: Int,
    private val videoHeight: Int,
    private val fps: Int = 30,
    private val phoneDelayMs: Long = 1_500,
    /** Simulate a navigation prompt (ducking test) every N ms; 0 = never. */
    private val naviEveryMs: Long = 12_000,
    private val log: (String) -> Unit = {},
) {
    @Volatile var running = false
        private set
    val received = java.util.concurrent.CopyOnWriteArrayList<Pair<Int, ByteArray>>()
    @Volatile var keyFrameRequested = 0
    @Volatile var opened: DongleMessage.Opened? = null
    private val writeLock = Any()
    private var streamer: Thread? = null

    /** Feed host->dongle bytes (call from the reader of the host stream). */
    private val parser = FrameParser { type, payload ->
        received += type to payload
        when (type) {
            MsgType.OPEN -> {
                val o = DongleMessage.parse(type, payload) as? DongleMessage.Opened
                opened = o
                log("Open ${o?.width}x${o?.height}")
                startSession()
            }
            MsgType.COMMAND -> {
                val c = (DongleMessage.parse(type, payload) as DongleMessage.Command).code
                if (c == Cmd.FRAME) keyFrameRequested++
                log("got command ${Cmd.name(c)} ($c)")
            }
        }
    }

    fun feedFromHost(b: ByteArray, off: Int, len: Int) = parser.feed(b, off, len)

    /** Pump the host->dongle stream until EOF. Blocks. */
    fun runHostReader(fromHost: InputStream) {
        val buf = ByteArray(16384)
        try {
            while (true) {
                val n = fromHost.read(buf)
                if (n < 0) break
                feedFromHost(buf, 0, n)
            }
        } catch (_: Exception) {
        }
        stop()
    }

    private fun send(type: Int, payload: ByteArray = Wire.EMPTY) {
        synchronized(writeLock) {
            toHost.write(Wire.header(type, payload.size))
            if (payload.isNotEmpty()) toHost.write(payload)
            toHost.flush()
        }
    }

    private fun u32(vararg v: Int): ByteArray {
        val b = ByteBuffer.allocate(4 * v.size).order(ByteOrder.LITTLE_ENDIAN)
        v.forEach { b.putInt(it) }
        return b.array()
    }

    private fun startSession() {
        if (running) return
        running = true
        streamer = Thread({ session() }, "mock-dongle").apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        streamer?.interrupt()
    }

    private fun session() {
        try {
            send(MsgType.COMMAND, u32(Cmd.WIFI_ENABLE))
            send(MsgType.BT_DEVICE_NAME, "NeoKit-Mock".toByteArray())
            send(MsgType.WIFI_DEVICE_NAME, "NeoKit-Mock".toByteArray())
            send(MsgType.BT_PAIRED_LIST, "00:11:22:33:44:55Mock Phone\n".toByteArray())
            send(MsgType.SOFTWARE_VERSION, "mock-2025.10.15".toByteArray())
            send(MsgType.BOX_SETTINGS, """{"boxType":"MOCK","productType":"A15W","supportLinkType":"CarPlay,AndroidAuto"}""".toByteArray())
            opened?.let { send(MsgType.OPEN, u32(it.width, it.height, it.fps, it.format, it.packetMax, it.boxVersion, it.phoneMode)) }
            Thread.sleep(phoneDelayMs)
            send(MsgType.COMMAND, u32(Cmd.BT_CONNECTED))
            send(MsgType.PLUGGED, u32(PhoneType.ANDROID_AUTO, 1))
            send(MsgType.PHASE, u32(8))
            audioCommand(1, AudioCmd.OUTPUT_START, 4)
            audioCommand(1, AudioCmd.MEDIA_START, 4)
            val frameNs = 1_000_000_000L / fps
            var next = System.nanoTime()
            var i = 0
            val t0 = System.currentTimeMillis()
            var naviOn = false
            var phase = 0.0
            var lastAudio = System.nanoTime()
            val samplesPer20ms = 960
            while (running) {
                // video
                var au = video[i % video.size]
                if (keyFrameRequested > 0) {
                    // jump to the next key frame
                    val k = (i until i + video.size).firstOrNull { H264.isKeyFrame(video[it % video.size]) }
                    if (k != null) { i = k; au = video[i % video.size] }
                    keyFrameRequested = 0
                }
                val vb = ByteBuffer.allocate(20 + au.size).order(ByteOrder.LITTLE_ENDIAN)
                vb.putInt(videoWidth).putInt(videoHeight).putInt(0).putInt(au.size).putInt(0).put(au)
                send(MsgType.VIDEO, vb.array())
                i++
                // audio: 20 ms chunks of 48 kHz stereo, media tone 440 Hz, navi tone 880 Hz on audioType 2
                while (System.nanoTime() - lastAudio >= 20_000_000L) {
                    lastAudio += 20_000_000L
                    val pcm = ByteBuffer.allocate(12 + samplesPer20ms * 4).order(ByteOrder.LITTLE_ENDIAN)
                    pcm.putInt(4).putFloat(0f).putInt(1)
                    for (s in 0 until samplesPer20ms) {
                        val v = (sin(phase) * 3000).toInt().toShort()
                        phase += 2 * PI * 440 / 48000
                        pcm.putShort(v).putShort(v)
                    }
                    send(MsgType.AUDIO, pcm.array())
                    if (naviOn) {
                        val nb = ByteBuffer.allocate(12 + 320 * 2).order(ByteOrder.LITTLE_ENDIAN)
                        nb.putInt(5).putFloat(0f).putInt(2)
                        for (s in 0 until 320) nb.putShort((sin(2 * PI * 880 * s / 16000) * 6000).toInt().toShort())
                        send(MsgType.AUDIO, nb.array())
                    }
                }
                if (naviEveryMs > 0) {
                    val t = (System.currentTimeMillis() - t0) % naviEveryMs
                    val want = t in (naviEveryMs - 3000) until naviEveryMs
                    if (want != naviOn) {
                        naviOn = want
                        audioCommand(2, if (want) AudioCmd.NAVI_START else AudioCmd.NAVI_STOP, 5)
                    }
                }
                next += frameNs
                val sleep = (next - System.nanoTime()) / 1_000_000
                if (sleep > 0) Thread.sleep(sleep) else next = System.nanoTime()
            }
        } catch (_: InterruptedException) {
        } catch (e: Exception) {
            log("session ended: $e")
        }
        running = false
    }

    private fun audioCommand(audioType: Int, cmd: Int, decodeType: Int) {
        val b = ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(decodeType).putFloat(0f).putInt(audioType).put(cmd.toByte())
        send(MsgType.AUDIO, b.array())
    }
}
