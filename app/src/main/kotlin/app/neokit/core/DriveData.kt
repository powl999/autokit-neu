package app.neokit.core

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.AtomicFile
import app.neokit.logic.AccelTimer
import app.neokit.logic.SpeedSource
import app.neokit.logic.TripComputer
import java.io.File

/**
 * Trip computer and acceleration timer, fed from GPS and OBD2 on a background thread. The radio loses
 * power without warning, so the state is written every few seconds with [AtomicFile] (new file +
 * rename), never only on exit.
 */
object DriveData {
    class AccelResult(val kind: String, val at: Long, val ms: Long, val source: SpeedSource, val curve: List<Pair<Long, Float>>)

    val kinds = linkedMapOf("0-100" to (0f to 100f), "0-60" to (0f to 60f), "100-200" to (100f to 200f))

    private lateinit var tripFile: AtomicFile
    private lateinit var accelFile: AtomicFile
    private val thread = HandlerThread("neokit-drive").apply { start() }
    val handler = Handler(thread.looper)
    val trips = TripComputer()
    @Volatile var timer: AccelTimer? = null; private set
    @Volatile var timerKind = ""; private set
    val results = ArrayList<AccelResult>()
    @Volatile private var dirty = false
    @Volatile var lastObdAt = -1L; private set
    @Volatile var sampleRateHz = 0f; private set
    private var samples = 0
    private var rateFrom = SystemClock.elapsedRealtime()
    private var recorded = false          // result of the current run already stored

    fun init(ctx: Context) {
        val dir = ctx.filesDir
        tripFile = AtomicFile(File(dir, "trip.txt"))
        accelFile = AtomicFile(File(dir, "accel.txt"))
        handler.post {
            runCatching { trips.restore(String(tripFile.readFully()), System.currentTimeMillis(), keepSession = false) }
            runCatching { String(accelFile.readFully()).lines().mapNotNullTo(results) { decode(it) } }
            AppLog.i("drive", "restored trip A ${"%.1f".format(trips.a.distM / 1000)} km, ${results.size} measurements")
        }
        handler.postDelayed(saver, 5_000)
    }

    val source: SpeedSource get() = if (lastObdAt >= 0 && SystemClock.elapsedRealtime() - lastObdAt < 3_000) SpeedSource.OBD else SpeedSource.GPS

    /** GPS fix (called on the GPS thread). */
    fun gps(kmh: Float, stepM: Double?, accuracyM: Float) = handler.post {
        val t = SystemClock.elapsedRealtime()
        trips.sample(t, kmh, SpeedSource.GPS, stepM, accuracyM)
        if (source == SpeedSource.GPS && !simActive) timerSample(t, kmh)
        count(); dirty = true
    }

    /** True while the OBD simulator runs: the timer then listens to it only. */
    @Volatile var simActive = false

    /** OBD2 speed (called on the OBD thread). */
    fun obd(kmh: Float, simulated: Boolean = false) = handler.post {
        val t = SystemClock.elapsedRealtime()
        if (simulated) { timerSample(t, kmh, SpeedSource.SIM); return@post }   // simulator: timer test only, never trips
        lastObdAt = t
        trips.sample(t, kmh, SpeedSource.OBD)
        timerSample(t, kmh)
        count(); dirty = true
    }

    private fun count() {
        samples++
        val el = SystemClock.elapsedRealtime() - rateFrom
        if (el >= 5_000) { sampleRateHz = samples * 1000f / el; samples = 0; rateFrom = SystemClock.elapsedRealtime() }
    }

    private fun timerSample(t: Long, kmh: Float, src: SpeedSource = source) {
        val tm = timer ?: return
        tm.sample(t, kmh)
        if (tm.state == AccelTimer.State.DONE && !recorded) {
            synchronized(results) {
                results.add(0, AccelResult(timerKind, System.currentTimeMillis(), tm.resultMs, src, tm.curve.toList()))
                while (results.size > 50) results.removeAt(results.size - 1)
            }
            recorded = true
            saveAccel()
        }
    }

    /** Arms a measurement (UI only allows this while standing). */
    fun arm(kind: String) = handler.post {
        val (f, t) = kinds[kind] ?: return@post
        timer = AccelTimer(f, t); timerKind = kind; recorded = false
    }

    fun disarm() = handler.post { timer = null; timerKind = "" }

    fun best(kind: String): AccelResult? = synchronized(results) { results.filter { it.kind == kind && it.source != SpeedSource.SIM }.minByOrNull { it.ms } }

    fun resetTrip(which: Char) = handler.post {
        val now = System.currentTimeMillis()
        when (which) { 'a' -> trips.a.reset(now); 'b' -> trips.b.reset(now); 's' -> trips.session.reset(now) }
        dirty = true; saveTrip()
    }

    fun setTank(litres: Float) = handler.post { trips.setTank(litres); dirty = true; saveTrip() }

    fun resultsCopy(): List<AccelResult> = synchronized(results) { results.toList() }

    fun clearResults() = handler.post { synchronized(results) { results.clear() }; saveAccel() }

    private val saver = object : Runnable {
        override fun run() { if (dirty) saveTrip(); handler.postDelayed(this, 5_000) }
    }

    private fun saveTrip() {
        dirty = false
        write(tripFile, trips.encode())
    }

    private fun saveAccel() = write(accelFile, resultsCopy().joinToString("\n") { encode(it) })

    private fun write(f: AtomicFile, text: String) {
        val out = runCatching { f.startWrite() }.getOrNull() ?: return
        try { out.write(text.toByteArray()); f.finishWrite(out) } catch (e: Exception) { f.failWrite(out); AppLog.w("drive", "save failed", e) }
    }

    private fun encode(r: AccelResult) = listOf(r.kind, r.at, r.ms, r.source.name, r.curve.joinToString(";") { "${it.first}:${it.second}" }).joinToString("|")

    private fun decode(l: String): AccelResult? = runCatching {
        val p = l.split('|')
        val curve = if (p[4].isEmpty()) emptyList() else p[4].split(';').map { it.substringBefore(':').toLong() to it.substringAfter(':').toFloat() }
        AccelResult(p[0], p[1].toLong(), p[2].toLong(), SpeedSource.valueOf(p[3]), curve)
    }.getOrNull()
}
