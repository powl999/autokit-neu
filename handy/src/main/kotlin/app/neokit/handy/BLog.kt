package app.neokit.handy

import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * In-memory log (last 600 lines) for the screen and the export. Never write positions, codes or
 * secrets here; as a safety net anything that looks like a coordinate is masked.
 */
object BLog {
    private val lines = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT)
    private val coord = Regex("-?\\d{1,3}\\.\\d{3,}")

    @Synchronized
    fun i(msg: String) {
        val clean = coord.replace(msg, "…")
        Log.i("HandyBruecke", clean)
        lines.addLast(fmt.format(Date()) + "  " + clean)
        while (lines.size > 600) lines.removeFirst()
    }

    @Synchronized fun text(): String = lines.joinToString("\n")
    @Synchronized fun last(n: Int): List<String> = lines.toList().takeLast(n)
}
