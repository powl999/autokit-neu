package app.neokit.core

import android.os.Build
import android.os.Process
import android.os.SystemClock

/**
 * Start-up timeline: cold start -> USB -> handshake -> first frame. Times are elapsedRealtime ms.
 * Shown on the diagnose screen and written to the log.
 */
object Marks {
    enum class M {
        PROCESS_START, APP_CREATE, ACTIVITY_VISIBLE, SERVICE_START, DONGLE_FOUND, PERMISSION, USB_OPEN,
        INIT_SENT, FIRST_MESSAGE, PHONE_PLUGGED, FIRST_VIDEO, FIRST_FRAME,
        // GlassDrive (12g): the phone streams its own picture, so "ignition -> first picture" is
        // measured from process start through the receiver's handshake to the decoded frame.
        GD_SERVER_UP, GD_HANDSHAKE, GD_FIRST_PICTURE,
    }

    private val t = LongArray(M.values().size) { -1 }

    init {
        t[M.PROCESS_START.ordinal] = if (Build.VERSION.SDK_INT >= 24) Process.getStartElapsedRealtime() else SystemClock.elapsedRealtime()
    }

    fun mark(m: M, at: Long = SystemClock.elapsedRealtime()) {
        if (t[m.ordinal] >= 0) return
        t[m.ordinal] = at
        AppLog.i("mark", "${m.name} +${at - t[0]} ms")
    }

    /** New connection attempt: keep process/app/activity marks, clear the rest. */
    fun resetSession() {
        for (m in M.values()) if (m.ordinal >= M.SERVICE_START.ordinal + 1) t[m.ordinal] = -1
    }

    /** GlassDrive reconnect: keep everything up to the receiver being up, clear the handshake and picture. */
    fun resetGlassDrive() {
        for (m in M.values()) if (m.ordinal >= M.GD_SERVER_UP.ordinal + 1) t[m.ordinal] = -1
    }

    fun get(m: M) = t[m.ordinal]

    /** (label, absolute ms since process start or -1, delta to previous set mark) */
    fun rows(): List<Triple<M, Long, Long>> {
        val base = t[0]
        var prev = base
        return M.values().map { m ->
            val v = t[m.ordinal]
            if (v < 0) Triple(m, -1L, -1L) else Triple(m, v - base, v - prev).also { prev = v }
        }
    }
}
