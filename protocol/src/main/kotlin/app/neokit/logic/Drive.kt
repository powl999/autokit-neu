package app.neokit.logic

import kotlin.math.max

/** Where a speed sample comes from: OBD2 (car's own speed) is better than GPS. */
enum class SpeedSource { GPS, OBD, SIM }   // SIM = OBD simulator, only for the timer, never for trips

/** One trip: distance, time driving and standing, maximum. */
class Trip(var distM: Double = 0.0, var driveMs: Long = 0, var standMs: Long = 0, var maxKmh: Float = 0f, var since: Long = 0) {
    val avgKmh: Float get() = if (driveMs < 10_000) 0f else (distM / 1000.0 / (driveMs / 3_600_000.0)).toFloat()
    fun reset(now: Long) { distM = 0.0; driveMs = 0; standMs = 0; maxKmh = 0f; since = now }
    fun copy() = Trip(distM, driveMs, standMs, maxKmh, since)
    fun encode() = "$distM,$driveMs,$standMs,$maxKmh,$since"

    companion object {
        fun decode(s: String?): Trip? = runCatching {
            val p = s!!.split(',')
            Trip(p[0].toDouble(), p[1].toLong(), p[2].toLong(), p[3].toFloat(), p[4].toLong())
        }.getOrNull()
    }
}

/**
 * Trip computer for trip A, trip B and "since start". Fed with speed samples (GPS fix or OBD2).
 * Against phantom kilometres while standing: GPS samples below [GPS_MOVING_KMH] or with poor
 * accuracy add no distance, GPS jumps larger than the speed allows are capped.
 */
class TripComputer {
    val a = Trip()
    val b = Trip()
    val session = Trip()
    private var lastT = -1L
    private var lastSource = SpeedSource.GPS
    private var lastObdAt = -1L

    /** Range estimate: tank content entered by the user and the distance driven since then. */
    var tankL = 0f
    var sinceFillM = 0.0        // distance since the tank content was entered

    /**
     * [t] ms (monotonic), [kmh] speed, [stepM] GPS distance since the previous fix (null for OBD),
     * [accuracyM] GPS accuracy (-1 unknown).
     */
    fun sample(t: Long, kmh: Float, source: SpeedSource, stepM: Double? = null, accuracyM: Float = -1f) {
        if (source == SpeedSource.OBD) lastObdAt = t
        // while OBD speed is live, GPS samples only update nothing (avoid double counting)
        if (source == SpeedSource.GPS && lastObdAt >= 0 && t - lastObdAt < 3_000) return
        if (lastT < 0 || t <= lastT) { lastT = t; lastSource = source; return }
        val dt = t - lastT
        lastT = t
        lastSource = source
        if (dt > MAX_GAP_MS) return                     // no data in between: count nothing
        val moving = when (source) {
            SpeedSource.OBD, SpeedSource.SIM -> kmh >= 1f
            SpeedSource.GPS -> kmh >= GPS_MOVING_KMH && (accuracyM < 0 || accuracyM <= GPS_MAX_ACCURACY_M)
        }
        var d = 0.0
        if (moving) {
            val bySpeed = kmh / 3.6 * dt / 1000.0
            d = if (source == SpeedSource.GPS && stepM != null) minOf(stepM, bySpeed * 1.5 + 5.0) else bySpeed
        }
        for (tr in listOf(a, b, session)) {
            if (moving) tr.driveMs += dt else tr.standMs += dt
            tr.distM += d
            if (moving) tr.maxKmh = max(tr.maxKmh, kmh)
        }
        sinceFillM += d
    }

    /** Remaining range in km from the tank content and a consumption in l/100 km; null = unknown. */
    fun rangeKm(consumptionL100: Float): Float? {
        if (tankL <= 0f || consumptionL100 <= 0.5f) return null
        val left = tankL - (sinceFillM / 1000.0 * consumptionL100 / 100.0).toFloat()
        return (left.coerceAtLeast(0f) / consumptionL100 * 100f)
    }

    fun setTank(litres: Float) { tankL = litres; sinceFillM = 0.0 }

    fun encode(): String = listOf("a=" + a.encode(), "b=" + b.encode(), "s=" + session.encode(),
        "tank=$tankL", "fill=$sinceFillM").joinToString("\n")

    /** Restores A, B and the tank; "since start" restarts with every process start if [keepSession] is false. */
    fun restore(text: String, now: Long, keepSession: Boolean) {
        val m = text.lines().mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.substring(0, it) to l.substring(it + 1) } }.toMap()
        Trip.decode(m["a"])?.let { copyInto(it, a) }
        Trip.decode(m["b"])?.let { copyInto(it, b) }
        if (keepSession) Trip.decode(m["s"])?.let { copyInto(it, session) } else session.reset(now)
        tankL = m["tank"]?.toFloatOrNull() ?: 0f
        sinceFillM = m["fill"]?.toDoubleOrNull() ?: 0.0
    }

    private fun copyInto(f: Trip, t: Trip) { t.distM = f.distM; t.driveMs = f.driveMs; t.standMs = f.standMs; t.maxKmh = f.maxKmh; t.since = f.since }

    companion object {
        const val GPS_MOVING_KMH = 3f
        const val GPS_MAX_ACCURACY_M = 30f
        const val MAX_GAP_MS = 5_000L
    }
}

/**
 * Acceleration timer (0–100, 0–60, 100–200 km/h). Threshold times are interpolated linearly
 * between the samples around them. The start of a standing run is extrapolated back from the first
 * two moving samples (constant acceleration), but not before the last standing sample.
 */
class AccelTimer(val fromKmh: Float, val toKmh: Float) {
    enum class State { IDLE, READY, RUNNING, DONE, ABORTED }

    var state = State.IDLE; private set
    var resultMs = -1L; private set
    var abortReason = ""; private set
    private val pts = ArrayList<Pair<Long, Float>>()   // absolute time, km/h
    /** (ms since start, km/h) of the run, for the small curve. */
    val curve: List<Pair<Long, Float>> get() = synchronized(this) {   // read from the UI thread while samples arrive
        if (startT < 0) emptyList() else listOf(0L to (if (standing) 0f else fromKmh)) + pts.map { (it.first - startT).coerceAtLeast(0) to it.second } }

    private val standing = fromKmh <= 0.5f
    private var prevT = -1L
    private var prevV = 0f
    private var lastStillT = -1L
    private var stillSince = -1L
    private var startT = -1L
    private var firstMoving: Pair<Long, Float>? = null
    private var peak = 0f

    @Synchronized fun reset() { state = State.IDLE; resultMs = -1; abortReason = ""; pts.clear(); prevT = -1; stillSince = -1; startT = -1; firstMoving = null; peak = 0f }

    @Synchronized fun sample(t: Long, v: Float) {
        val pt = prevT; val pv = prevV
        prevT = t; prevV = v
        if (pt >= 0 && t - pt > MAX_GAP_MS && state == State.RUNNING) { abort("Messlücke ${(t - pt) / 1000} s"); return }
        when (state) {
            State.IDLE, State.DONE, State.ABORTED -> if (standing) {
                if (v < STILL_KMH) {
                    if (stillSince < 0) stillSince = t
                    if (t - stillSince >= READY_STILL_MS && (state == State.IDLE)) state = State.READY
                    lastStillT = t
                } else stillSince = -1
            } else if (state == State.IDLE && v < fromKmh - 5) state = State.READY
            State.READY -> if (standing) {
                if (v < STILL_KMH) { lastStillT = t; return }
                // first moving sample
                firstMoving = t to v
                state = State.RUNNING
                startT = lastStillT       // refined with the second moving sample
                pts.clear()
                track(t, v)
            } else {
                if (pt >= 0 && pv < fromKmh && v >= fromKmh) {
                    startT = cross(pt, pv, t, v, fromKmh)
                    state = State.RUNNING
                    pts.clear()
                    track(t, v)
                    checkEnd(pt, pv, t, v)
                }
            }
            State.RUNNING -> {
                if (standing && firstMoving != null && pts.size == 1) refineStart(t, v)
                track(t, v)
                if (v < peak - DROP_KMH) { abort("Geschwindigkeit gefallen"); return }
                if (t - startT > MAX_RUN_MS) { abort("Zeitlimit"); return }
                checkEnd(pt, pv, t, v)
            }
        }
    }

    private fun refineStart(t2: Long, v2: Float) {
        val (t1, v1) = firstMoving ?: return
        if (v2 <= v1) return
        // v = a (t - t0): extrapolate back to v = 0
        val t0 = t1 - ((t2 - t1) * v1 / (v2 - v1)).toLong()
        startT = maxOf(t0, lastStillT)
    }

    private fun track(t: Long, v: Float) {
        peak = max(peak, v)
        pts += t to v
    }

    private fun checkEnd(pt: Long, pv: Float, t: Long, v: Float) {
        if (state != State.RUNNING || v < toKmh) return
        val endT = if (pv < toKmh && pt >= 0) cross(pt, pv, t, v, toKmh) else t
        resultMs = endT - startT
        state = State.DONE
    }

    private fun abort(why: String) { state = State.ABORTED; abortReason = why; stillSince = -1 }

    companion object {
        const val STILL_KMH = 1f
        const val READY_STILL_MS = 1_000L
        const val DROP_KMH = 8f
        const val MAX_GAP_MS = 2_500L
        const val MAX_RUN_MS = 60_000L

        /** Time where the line from (t1,v1) to (t2,v2) crosses [x]. */
        fun cross(t1: Long, v1: Float, t2: Long, v2: Float, x: Float): Long =
            if (v2 == v1) t2 else t1 + ((x - v1) / (v2 - v1) * (t2 - t1)).toLong()
    }
}
