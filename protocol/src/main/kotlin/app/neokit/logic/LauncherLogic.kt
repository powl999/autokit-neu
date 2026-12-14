package app.neokit.logic

/**
 * Pure launcher logic (no Android), unit-tested in this module: frame-time summary of a page switch,
 * redraw throttle of the speedometer, favourite order and hidden apps.
 */

/** Summary of the frame times during one page switch. */
data class FrameSummary(val frames: Int, val avgMs: Float, val maxMs: Float, val janky: Int) {
    override fun toString() = if (frames == 0) "—" else "%d Bilder, Ø %.1f ms, max %.1f ms, %d ruckelig".format(frames, avgMs, maxMs, janky)

    companion object {
        val EMPTY = FrameSummary(0, 0f, 0f, 0)

        /**
         * [frameNanos]: vsync timestamps of consecutive frames (Choreographer). A frame counts as janky
         * when it took longer than 1.5 refresh periods ([periodMs], e.g. 16.7 at 60 Hz, 19.4 at 51.6 Hz).
         */
        fun of(frameNanos: LongArray, periodMs: Float): FrameSummary {
            if (frameNanos.size < 2) return EMPTY
            var sum = 0f
            var max = 0f
            var janky = 0
            for (i in 1 until frameNanos.size) {
                val d = (frameNanos[i] - frameNanos[i - 1]) / 1_000_000f
                sum += d
                if (d > max) max = d
                if (d > periodMs * 1.5f) janky++
            }
            val n = frameNanos.size - 1
            return FrameSummary(n, sum / n, max, janky)
        }
    }
}

/** Collects summaries of all page switches since start: last, worst, total janky share. */
class FrameLog {
    var last = FrameSummary.EMPTY; private set
    var worst = FrameSummary.EMPTY; private set
    var switches = 0; private set
    private var frames = 0
    private var janky = 0

    fun add(s: FrameSummary) {
        if (s.frames == 0) return
        last = s
        if (s.maxMs > worst.maxMs) worst = s
        switches++
        frames += s.frames
        janky += s.janky
    }

    /** Share of janky frames over all switches, 0..100. */
    fun jankyPct(): Float = if (frames == 0) 0f else janky * 100f / frames
}

/**
 * Redraw only when the shown value changes, at most every [minIntervalMs] (30 per second = 33 ms).
 * [offer] returns the delay before the next draw: 0 = draw now, > 0 = draw later, -1 = nothing to do.
 */
class RedrawGate(private val minIntervalMs: Long = 33) {
    private var shown: Int? = null
    private var lastDrawAt = Long.MIN_VALUE / 2
    private var pending = false

    fun offer(value: Int, nowMs: Long): Long {
        if (value == shown && !pending) return -1
        shown = value
        val wait = lastDrawAt + minIntervalMs - nowMs
        if (wait <= 0) { lastDrawAt = nowMs; pending = false; return 0 }
        if (pending) return -1        // a delayed draw is already scheduled and will show the newest value
        pending = true
        return wait
    }

    /** The delayed draw happened. */
    fun drawn(nowMs: Long) { lastDrawAt = nowMs; pending = false }

    /** Force the next offer to draw (design or colours changed). */
    fun invalidate() { shown = null }
}

/** Favourites (ordered) and hidden apps, stored as '|'-separated package names. */
object AppLists {
    fun parse(s: String): List<String> = s.split('|').filter { it.isNotBlank() }.distinct()
    fun join(l: List<String>): String = l.joinToString("|")

    fun toggle(list: List<String>, pkg: String): List<String> = if (pkg in list) list - pkg else list + pkg

    /** Moves [pkg] by [delta] places (negative = towards the start), clamped. */
    fun move(list: List<String>, pkg: String, delta: Int): List<String> {
        val i = list.indexOf(pkg)
        if (i < 0) return list
        val j = (i + delta).coerceIn(0, list.size - 1)
        if (i == j) return list
        val m = list.toMutableList()
        m.removeAt(i)
        m.add(j, pkg)
        return m
    }

    /** Own app and the system settings can never be hidden (else the user could lock himself out). */
    fun canHide(pkg: String, ownPkg: String): Boolean = pkg != ownPkg && pkg !in NEVER_HIDE

    val NEVER_HIDE = setOf("com.android.settings")

    /** What the grid shows: all apps without hidden ones; favourites keep their order, missing ones dropped. */
    fun visible(all: List<String>, hidden: List<String>): List<String> = all.filter { it !in hidden }
    fun favourites(all: List<String>, favs: List<String>, hidden: List<String>): List<String> =
        favs.filter { it in all && it !in hidden }
}

/** Page order of the home screen and the steps between pages. */
object Pages {
    const val AUTO = 0
    const val SOUND = 1
    const val APPS = 2
    const val DASH = 3
    const val WIDGETS = 4
    const val COUNT = 5

    /** Next page in [dir] (+1/-1), wrapping around so a single key can cycle through all pages. */
    fun step(page: Int, dir: Int): Int = ((page + dir) % COUNT + COUNT) % COUNT
}
