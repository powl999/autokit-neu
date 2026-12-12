package app.neokit.core

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * App log: in-memory ring (diagnose screen) + rotating file (export to USB stick).
 * File writes happen on a background thread, batched; callers never block on I/O.
 */
object AppLog {
    private const val MAX_LINES = 3000
    private const val MAX_FILE = 1_000_000L
    private val ring = ArrayDeque<String>(MAX_LINES)
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    private lateinit var dir: File
    private var io: Handler? = null
    private val pending = StringBuilder()
    @Volatile var verbose = false
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<(String) -> Unit>()

    fun init(ctx: Context) {
        dir = File(ctx.filesDir, "logs").apply { mkdirs() }
        io = Handler(HandlerThread("log-io").apply { start() }.looper)
        i("log", "---- start ${Date()} ----")
    }

    fun d(tag: String, msg: String) { if (verbose) add('D', tag, msg) }
    fun i(tag: String, msg: String) = add('I', tag, msg)
    fun w(tag: String, msg: String, t: Throwable? = null) = add('W', tag, msg + (t?.let { ": $it" } ?: ""))
    fun e(tag: String, msg: String, t: Throwable? = null) = add('E', tag, msg + (t?.let { ": " + Log.getStackTraceString(it) } ?: ""))

    private fun add(level: Char, tag: String, msg: String) {
        val line: String
        synchronized(ring) {
            line = "${fmt.format(Date())} $level $tag: $msg"
            if (ring.size >= MAX_LINES) ring.removeFirst()
            ring.addLast(line)
            pending.append(line).append('\n')
        }
        when (level) { 'E' -> Log.e("NeoKit", "$tag: $msg"); 'W' -> Log.w("NeoKit", "$tag: $msg"); else -> Log.i("NeoKit", "$tag: $msg") }
        listeners.forEach { it(line) }
        io?.let { h -> if (!h.hasMessages(1)) h.sendMessageDelayed(android.os.Message.obtain(h) { flush() }.also { it.what = 1 }, 500) }
    }

    fun addListener(l: (String) -> Unit) = listeners.add(l)
    fun removeListener(l: (String) -> Unit) = listeners.remove(l)

    fun lines(): List<String> = synchronized(ring) { ring.toList() }

    private fun flush() {
        val text = synchronized(ring) { pending.toString().also { pending.setLength(0) } }
        if (text.isEmpty() || !::dir.isInitialized) return
        try {
            val f = File(dir, "neokit.log")
            if (f.length() > MAX_FILE) f.renameTo(File(dir, "neokit.1.log"))
            FileWriter(f, true).use { it.write(text) }
        } catch (e: Exception) {
            Log.w("NeoKit", "log write failed: $e")
        }
    }

    /** Full export text: files (old + current) followed by nothing else; caller adds device info. */
    fun exportText(): String {
        flush()
        val sb = StringBuilder()
        listOf("neokit.1.log", "neokit.log").map { File(dir, it) }.filter { it.exists() }.forEach { sb.append(it.readText()) }
        return sb.toString()
    }
}
