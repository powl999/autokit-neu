package app.neokit.obd

/**
 * Ring buffer of the newest values of a signal, for the trend graphs on the OBD2 page. Pure logic,
 * no Android: unit-testable. [series] gives the oldest value first; once full, the oldest falls out.
 */
class Trend(capacity: Int = 90) {
    private val buf = FloatArray(capacity.coerceAtLeast(1))
    private var count = 0
    private var head = 0   // where the next value comes

    fun add(v: Float) {
        buf[head] = v
        head = (head + 1) % buf.size
        if (count < buf.size) count++
    }

    /** All stored values, oldest first; empty until something was added. */
    fun series(): List<Float> {
        if (count == 0) return emptyList()
        val start = if (count < buf.size) 0 else head
        val out = ArrayList<Float>(count)
        for (i in 0 until count) out += buf[(start + i) % buf.size]
        return out
    }

    fun clear() { count = 0; head = 0 }
}