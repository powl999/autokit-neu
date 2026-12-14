package app.neokit.logic

/** One placed widget: type, cell position and size in the grid, optional setting (e.g. OBD value). */
data class WidgetSpec(val id: Int, val type: String, val x: Int, val y: Int, val w: Int, val h: Int, val cfg: String = "")

/**
 * Widget page layout: a fixed grid, widgets as rectangles that must not overlap or leave the grid.
 * Stored as text, one widget per line ("id|type|x|y|w|h|cfg").
 */
class WidgetGrid(val cols: Int, val rows: Int) {
    private val items = ArrayList<WidgetSpec>()
    val widgets: List<WidgetSpec> get() = items.toList()

    fun get(id: Int) = items.firstOrNull { it.id == id }

    private fun fits(s: WidgetSpec, ignore: Int = -1): Boolean {
        if (s.w < 1 || s.h < 1 || s.x < 0 || s.y < 0 || s.x + s.w > cols || s.y + s.h > rows) return false
        return items.none { o -> o.id != ignore && s.x < o.x + o.w && o.x < s.x + s.w && s.y < o.y + o.h && o.y < s.y + s.h }
    }

    /** New widget at the first free place (rows first); null if the page is full. */
    fun add(type: String, w: Int, h: Int, cfg: String = ""): WidgetSpec? {
        val id = (items.maxOfOrNull { it.id } ?: 0) + 1
        for (sw in listOf(w to h, 1 to 1)) for (y in 0 until rows) for (x in 0 until cols) {
            val s = WidgetSpec(id, type, x, y, sw.first, sw.second, cfg)
            if (fits(s)) { items += s; return s }
        }
        return null
    }

    /** Moves to the cell; false (unchanged) if it would overlap or leave the grid. */
    fun move(id: Int, x: Int, y: Int): Boolean = replace(id) { it.copy(x = x, y = y) }

    fun resize(id: Int, w: Int, h: Int): Boolean = replace(id) { it.copy(w = w, h = h) }

    fun setCfg(id: Int, cfg: String): Boolean = replace(id) { it.copy(cfg = cfg) }

    fun remove(id: Int): Boolean = items.removeAll { it.id == id }

    private fun replace(id: Int, f: (WidgetSpec) -> WidgetSpec): Boolean {
        val i = items.indexOfFirst { it.id == id }
        if (i < 0) return false
        val n = f(items[i])
        if (!fits(n, ignore = id)) return false
        items[i] = n
        return true
    }

    fun encode(): String = items.joinToString("\n") { "${it.id}|${it.type}|${it.x}|${it.y}|${it.w}|${it.h}|${it.cfg.replace('|', '/').replace('\n', ' ')}" }

    /** Loads a stored layout; broken or overlapping lines are skipped. */
    fun decode(text: String) {
        items.clear()
        text.lines().forEach { l ->
            val p = l.split('|')
            if (p.size < 6) return@forEach
            val s = runCatching { WidgetSpec(p[0].toInt(), p[1], p[2].toInt(), p[3].toInt(), p[4].toInt(), p[5].toInt(), p.getOrElse(6) { "" }) }.getOrNull()
            if (s != null && items.none { it.id == s.id } && fits(s)) items += s
        }
    }
}
