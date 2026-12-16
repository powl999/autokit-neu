package app.neokit.ui

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import app.neokit.R
import app.neokit.core.AppLog
import app.neokit.core.DeviceInfo
import app.neokit.core.Marks
import app.neokit.core.PairStatus
import app.neokit.link.DongleState
import app.neokit.link.NativeLink
import app.neokit.link.Stat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Text export: storage picker (USB stick works there) or Downloads. No adb needed. */
object Export {
    const val REQ_CREATE = 4711
    private var pending: String? = null

    fun stamp(): String = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

    fun pick(act: Activity, fileName: String, text: String) {
        pending = text
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/plain")
            .putExtra(Intent.EXTRA_TITLE, fileName)
        try {
            act.startActivityForResult(i, REQ_CREATE)
        } catch (e: Exception) {
            Toast.makeText(act, act.getString(R.string.export_no_picker), Toast.LENGTH_LONG).show()
            toDownloads(act, fileName, text)
        }
    }

    fun onResult(act: Activity, requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != REQ_CREATE) return false
        val text = pending ?: return true
        pending = null
        val uri: Uri = data?.data ?: return true
        if (resultCode != Activity.RESULT_OK) return true
        try {
            act.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
            Toast.makeText(act, act.getString(R.string.export_done, uri.lastPathSegment ?: ""), Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            AppLog.e("export", "write failed", e)
            Toast.makeText(act, act.getString(R.string.export_failed, e.message ?: ""), Toast.LENGTH_LONG).show()
        }
        return true
    }

    fun toDownloads(act: Activity, fileName: String, text: String) {
        if (Build.VERSION.SDK_INT < 29) {
            Toast.makeText(act, act.getString(R.string.export_downloads_old), Toast.LENGTH_LONG).show()
            return
        }
        try {
            val cv = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            }
            val uri = act.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: error("insert failed")
            act.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
            Toast.makeText(act, act.getString(R.string.export_done, "Download/$fileName"), Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            AppLog.e("export", "downloads failed", e)
            Toast.makeText(act, act.getString(R.string.export_failed, e.message ?: ""), Toast.LENGTH_LONG).show()
        }
    }

    /** Everything Paul needs to diagnose without adb. */
    fun fullReport(act: Activity): String {
        val sb = StringBuilder()
        sb.append(DeviceInfo.text(act)).append('\n')
        java.io.File(act.filesDir, "last-crash.txt").takeIf { it.exists() }?.let { sb.append("== Letzter Absturz ==\n").append(it.readText()).append("\n\n") }
        sb.append("== Dongle ==\n")
        sb.append("Firmware: ${DongleState.firmware}\nProdukt: ${DongleState.productType} HW: ${DongleState.hwVersion}\n")
        sb.append("USB: ${DongleState.usbInfo}\nZustand: ${DongleState.state}\nHandy: ${DongleState.phoneName} ${DongleState.phoneModel} ${DongleState.linkType}\n")
        sb.append("Decoder: ${DongleState.decoderName} lowLatency=${DongleState.decoderLowLatency} Video ${DongleState.videoW}x${DongleState.videoH}\n")
        sb.append("WLAN-Band: ${DongleState.bandText(act)} / Phase: ${DongleState.phase} / letzter Fehler: ${DongleState.lastError}\n")
        sb.append("BoxSettings: ${DongleState.boxRaw}\n\n== Zeitmarken (ms seit Prozessstart / Abstand) ==\n")
        Marks.rows().forEach { (m, at, d) -> sb.append("${m.name.padEnd(18)} ${if (at < 0) "-" else "$at / +$d"}\n") }
        if (NativeLink.loaded) {
            val st = LongArray(Stat.COUNT).also { NativeLink.nativeStats(it) }
            sb.append("\n== Zähler ==\n").append(st.joinToString(" ")).append('\n')
        }
        sb.append("\n== Startbildschirm ==\n")
        LauncherStats.rows().forEach { (k, v) -> sb.append("$k: $v\n") }
        EmbedProbe.report().takeIf { it.isNotEmpty() }?.let { sb.append(it).append('\n') }
        // Kopplungs-Log für Paul ohne adb (USB-Stick): Zustand + obdpair-Zeilen, keine Fahrzeugdaten.
        sb.append("\n== OBD-Kopplung ==\n").append(PairStatus.report())
        sb.append("\n== Log ==\n").append(AppLog.exportText())
        return sb.toString()
    }
}
