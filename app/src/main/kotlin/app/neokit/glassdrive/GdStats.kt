package app.neokit.glassdrive

import android.os.SystemClock
import app.neokit.core.Marks

/** Rolling samples with median / percentile. Thread safe. */
class GdSamples(private val capacity: Int = 300) {
    private val buf = DoubleArray(capacity)
    private var n = 0
    private var head = 0
    @Volatile var total = 0L; private set

    @Synchronized fun add(v: Double) {
        if (v.isNaN()) return
        buf[head] = v; head = (head + 1) % capacity
        if (n < capacity) n++
        total++
    }

    @Synchronized fun percentile(p: Double): Double {
        if (n == 0) return Double.NaN
        val s = buf.copyOf(n).also { it.sort() }
        val idx = (p / 100.0) * (n - 1)
        val lo = idx.toInt(); val hi = minOf(lo + 1, n - 1)
        return s[lo] + (s[hi] - s[lo]) * (idx - lo)
    }

    fun median() = percentile(50.0)
    @Synchronized fun count() = n
    @Synchronized fun clear() { n = 0; head = 0; total = 0 }
}

/** Everything the radio measures about the GlassDrive picture; shown in the diagnostics overlay. */
class GdStats {
    val latency = GdSamples()          // touch down/up sent -> answering frame shown (ms)
    val moveLatency = GdSamples()      // finger move sent -> answering frame shown (ms)
    val decode = GdSamples()           // input queued -> output shown (ms)
    val rtt = GdSamples(60)            // ping round trip (ms)
    val gaps = GdSamples()             // time between shown frames while a finger is down (ms)
    @Volatile var framesShown = 0L
    @Volatile var framesIn = 0L
    @Volatile var bytesIn = 0L
    @Volatile var stutters = 0L        // gaps > 70 ms while a finger is down
    @Volatile var decoderDrops = 0L
    @Volatile var firstFrameMs = 0L    // connect -> first picture
    @Volatile var connectedAt = 0L
    @Volatile var phone: Map<String, String> = emptyMap()
    @Volatile var stream: Map<String, String> = emptyMap()
    @Volatile var phoneStats: Map<String, String> = emptyMap()
    @Volatile var decoderName = ""
    @Volatile var decoderLowLatency = false

    private val shownTimes = ArrayDeque<Long>()
    private val inBytes = ArrayDeque<Pair<Long, Int>>()
    @Volatile private var lastShownMs = 0L
    @Volatile var fingerDown = false
    // a gap counts only if the finger moved before this frame and before the previous one:
    // idle repeats (every 100 ms on a still screen) and taps are not stutter
    @Volatile private var movedSinceShown = false
    private var movedBeforePrev = false

    fun moved() { movedSinceShown = true }

    @Synchronized fun onFrameIn(bytes: Int) {
        val now = SystemClock.elapsedRealtime()
        framesIn++; bytesIn += bytes
        inBytes.addLast(now to bytes)
        while (inBytes.isNotEmpty() && now - inBytes.first().first > 2_000) inBytes.removeFirst()
    }

    @Synchronized fun onShown() {
        val now = SystemClock.elapsedRealtime()
        framesShown++
        val moved = movedSinceShown
        if (fingerDown && moved && movedBeforePrev && lastShownMs > 0) {
            val g = (now - lastShownMs).toDouble()
            gaps.add(g)
            if (g > 70) stutters++
        }
        movedBeforePrev = moved && fingerDown
        movedSinceShown = false
        lastShownMs = now
        shownTimes.addLast(now)
        while (shownTimes.isNotEmpty() && now - shownTimes.first() > 1_000) shownTimes.removeFirst()
        if (firstFrameMs == 0L && connectedAt > 0) firstFrameMs = now - connectedAt
    }

    @Synchronized fun fps(): Int {
        val now = SystemClock.elapsedRealtime()
        while (shownTimes.isNotEmpty() && now - shownTimes.first() > 1_000) shownTimes.removeFirst()
        return shownTimes.size
    }

    @Synchronized fun kbps(): Int {
        val now = SystemClock.elapsedRealtime()
        while (inBytes.isNotEmpty() && now - inBytes.first().first > 2_000) inBytes.removeFirst()
        return (inBytes.sumOf { it.second } * 8L / 2_000).toInt()
    }

    fun reset() {
        latency.clear(); moveLatency.clear(); decode.clear(); rtt.clear(); gaps.clear()
        framesShown = 0; framesIn = 0; bytesIn = 0; stutters = 0; decoderDrops = 0; firstFrameMs = 0
        synchronized(this) { shownTimes.clear(); inBytes.clear(); lastShownMs = 0 }
    }

    /** Lines for the diagnostics overlay and the log. */
    fun summary(): List<String> {
        fun f(v: Double) = if (v.isNaN()) "–" else "%.0f".format(v)
        // 12g: ignition -> first picture, measured on the radio's own clock (Marks).
        val start = Marks.get(Marks.M.PROCESS_START)
        val pic = Marks.get(Marks.M.GD_FIRST_PICTURE)
        val up = if (start >= 0 && pic >= 0) "${pic - start} ms ab Prozessstart" else "–"
        return listOf(
            "Bild: ${fps()} fps, ${kbps()} kbit/s, ${framesShown} Bilder, erstes Bild nach ${if (firstFrameMs > 0) "$firstFrameMs ms" else "–"}",
            "Erstbild gesamt: $up (Prozessstart → erster Bild)",
            "Touch→Bild: Median ${f(latency.median())} ms, p90 ${f(latency.percentile(90.0))} ms (n=${latency.count()}) · Ziehen ${f(moveLatency.median())} ms",
            "Dekodieren: Median ${f(decode.median())} ms · Ping ${f(rtt.median())} ms",
            "Wischen: Lücke p95 ${f(gaps.percentile(95.0))} ms, Ruckler (>70 ms) $stutters",
            "Decoder $decoderName${if (decoderLowLatency) " (low latency)" else ""}, Fehler $decoderDrops",
            "Encoder ${stream["enc"] ?: "–"}${if (stream["lowLatency"] == "1") " (low latency)" else ""}, Ziel ${phoneStats["kbps"] ?: "–"} kbit/s, verworfen ${phoneStats["dropped"] ?: "0"}",
            "Handy ${phone["maker"] ?: ""} ${phone["name"] ?: "–"}, Android ${phone["android"] ?: "–"}, GlassDrive ${phone["app"] ?: "–"}",
        )
    }
}
