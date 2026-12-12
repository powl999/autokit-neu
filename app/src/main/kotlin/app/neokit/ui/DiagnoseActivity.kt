package app.neokit.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import android.widget.TextView
import app.neokit.R
import app.neokit.core.AppLog
import app.neokit.core.Marks
import app.neokit.link.DongleState
import app.neokit.link.LinkService
import app.neokit.link.NativeLink
import app.neokit.link.Stat
import app.neokit.protocol.Cmd

/** Live values (refreshed twice a second only while visible), time marks, log tail, export. */
class DiagnoseActivity : BaseActivity() {
    private val h = Handler(Looper.getMainLooper())
    private val values = LinkedHashMap<String, TextView>()
    private val stats = LongArray(Stat.COUNT)
    private val prev = LongArray(Stat.COUNT)
    private var prevAt = 0L
    private var logView: TextView? = null
    private var marksBox: LinearLayout? = null
    private var launcherBox: LinearLayout? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        render()
    }

    override fun render() {
        values.clear()
        val col = ui.page(getString(R.string.title_diagnose), actions = listOf(
            getString(R.string.btn_export) to { Export.pick(this, "neokit-diagnose-${Export.stamp()}.txt", Export.fullReport(this)) }))
        fun card(title: Int, vararg keys: Int) {
            val c = ui.card(col, getString(title))
            keys.forEach { k -> values[getString(k)] = ui.row(c, getString(k), "—") }
        }
        card(R.string.sec_link, R.string.d_state, R.string.d_transport, R.string.d_usb, R.string.d_firmware, R.string.d_phone,
            R.string.d_phase, R.string.d_band, R.string.d_last_cmd, R.string.d_last_error, R.string.d_rx, R.string.d_tx, R.string.d_resync, R.string.d_last_rx)
        card(R.string.sec_video, R.string.d_decoder, R.string.d_size, R.string.d_fps, R.string.d_frames, R.string.d_latency,
            R.string.d_busy, R.string.d_dec_errors, R.string.d_bitrate)
        card(R.string.sec_audio, R.string.d_sinks, R.string.d_roles, R.string.d_audio_bytes, R.string.d_underruns, R.string.d_audio_lat,
            R.string.d_mic)
        val lsc = ui.card(col, getString(R.string.sec_launcher_stats))
        launcherBox = lsc
        val mc = ui.card(col, getString(R.string.sec_marks))
        marksBox = mc
        val bc = ui.card(col, getString(R.string.sec_actions))
        ui.buttonRow(bc, getString(R.string.btn_reconnect) to { LinkService.instance?.restartSession("diagnose") },
            getString(R.string.btn_keyframe) to { LinkService.instance?.sendCommand(Cmd.FRAME) })
        ui.buttonRow(bc, getString(R.string.btn_reset_stats) to { if (NativeLink.loaded) NativeLink.nativeResetStats() },
            getString(R.string.btn_export_downloads) to { Export.toDownloads(this, "neokit-diagnose-${Export.stamp()}.txt", Export.fullReport(this)) })
        val lc = ui.card(col, getString(R.string.sec_log))
        logView = ui.text("", 12f, mono = true).also { lc.addView(it) }
        refresh()
    }

    private val tick = object : Runnable {
        override fun run() { refresh(); h.postDelayed(this, 500) }
    }

    override fun onResume() { super.onResume(); h.post(tick) }
    override fun onPause() { h.removeCallbacks(tick); super.onPause() }

    private fun set(k: Int, v: String) { values[getString(k)]?.text = v }

    private fun kb(b: Long) = if (b > 10 * 1024 * 1024) "${b / (1024 * 1024)} MB" else "${b / 1024} KB"

    private fun refresh() {
        val now = System.currentTimeMillis()
        if (NativeLink.loaded) NativeLink.nativeStats(stats)
        val dt = (now - prevAt).coerceAtLeast(1)
        val s = DongleState
        set(R.string.d_state, LinkService.stateText(this, s.state))
        set(R.string.d_transport, s.transport)
        set(R.string.d_usb, s.usbInfo.ifEmpty { "—" })
        set(R.string.d_firmware, listOf(s.firmware, s.productType, s.hwVersion).filter { it.isNotEmpty() }.joinToString(" / ").ifEmpty { "—" })
        set(R.string.d_phone, listOf(s.phoneName, s.phoneModel, s.linkType).filter { it.isNotEmpty() }.joinToString(" / ").ifEmpty { "—" })
        set(R.string.d_phase, if (s.phase >= 0) "${s.phase}" else "—")
        set(R.string.d_band, s.bandText(this))
        set(R.string.d_last_cmd, s.lastCommand.ifEmpty { "—" })
        set(R.string.d_last_error, s.lastError.ifEmpty { "—" })
        set(R.string.d_rx, "${kb(stats[Stat.RX_BYTES])} / ${stats[Stat.RX_MSGS]} msg")
        set(R.string.d_tx, "${kb(stats[Stat.TX_BYTES])} / ${stats[Stat.TX_MSGS]} msg")
        set(R.string.d_resync, "${stats[Stat.RESYNCS]} / USB-Fehler ${stats[Stat.USB_ERRORS]}")
        set(R.string.d_last_rx, "${stats[Stat.LAST_RX_MS_AGO]} ms")
        set(R.string.d_decoder, (s.decoderName.ifEmpty { "—" }) + if (s.decoderLowLatency) " (low-latency)" else "")
        set(R.string.d_size, if (stats[Stat.VIDEO_W] > 0) "${stats[Stat.VIDEO_W]} x ${stats[Stat.VIDEO_H]}" else "—")
        set(R.string.d_fps, "%.1f".format(stats[Stat.FPS_X100] / 100.0))
        set(R.string.d_frames, "in ${stats[Stat.VIDEO_IN]} / dec ${stats[Stat.VIDEO_DECODED]} / drop ${stats[Stat.VIDEO_DROPPED]} / key-req ${stats[Stat.KEYFRAME_REQ]}")
        set(R.string.d_latency, "Ø ${stats[Stat.DECODE_LAT_US_AVG] / 1000.0} ms / max ${stats[Stat.DECODE_LAT_US_MAX] / 1000.0} ms")
        set(R.string.d_busy, "${stats[Stat.DECODE_BUSY_PCT]} % " + getString(R.string.estimated))
        set(R.string.d_dec_errors, "${stats[Stat.DECODER_ERRORS]}")
        if (prevAt > 0) set(R.string.d_bitrate, "%.0f kbit/s".format((stats[Stat.VIDEO_BYTES] - prev[Stat.VIDEO_BYTES]) * 8.0 / dt))
        val roleNames = resources.getStringArray(R.array.audio_roles)
        set(R.string.d_sinks, s.audioSinks.mapIndexedNotNull { i, k -> k?.let { "${roleNames[i]}=$it" } }.joinToString(", ").ifEmpty { "—" })
        set(R.string.d_roles, roleNames.filterIndexed { i, _ -> s.activeRoles.getOrElse(i) { false } }.joinToString(", ").ifEmpty { "—" })
        set(R.string.d_audio_bytes, "${kb(stats[Stat.AUDIO_BYTES])} / drop ${stats[Stat.AUDIO_DROPPED]}")
        set(R.string.d_underruns, "${stats[Stat.AUDIO_UNDERRUNS]}")
        set(R.string.d_audio_lat, "${stats[Stat.AUDIO_LAT_MS]} ms")
        set(R.string.d_mic, (if (s.micActive) "aktiv %.0f %%".format(s.micLevel * 100) else "aus") + " / ${kb(stats[Stat.MIC_BYTES])}")
        System.arraycopy(stats, 0, prev, 0, stats.size)
        prevAt = now
        launcherBox?.let { box ->
            while (box.childCount > 1) box.removeViewAt(1)
            LauncherStats.rows().forEach { (k, v) -> ui.row(box, k, v) }
            EmbedProbe.report().takeIf { it.isNotEmpty() }?.let { box.addView(ui.text(it, 12f, mono = true)) }
        }
        marksBox?.let { box ->
            while (box.childCount > 1) box.removeViewAt(1)
            Marks.rows().forEach { (m, at, d) -> ui.row(box, m.name.lowercase().replace('_', ' '), if (at < 0) "—" else "$at ms  (+$d)") }
        }
        logView?.text = AppLog.lines().takeLast(120).reversed().joinToString("\n")
    }
}
