package app.neokit.core

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.usb.UsbManager
import android.media.AudioManager
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowInsets
import app.neokit.BuildConfigShim
import app.neokit.audio.MicCapture
import app.neokit.link.NativeLink
import app.neokit.protocol.DisplayFacts
import java.io.File

/** Facts about the radio (Info page + export). Everything is read on demand, nothing is polled. */
object DeviceInfo {
    data class Decoder(val name: String, val hardware: Boolean?, val maxW: Int, val maxH: Int, val lowLatency: Boolean?, val fps720: String)

    fun prop(key: String): String = try {
        val c = Class.forName("android.os.SystemProperties")
        c.getMethod("get", String::class.java).invoke(null, key) as String
    } catch (e: Exception) { "" }

    fun soc(): String {
        val parts = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 31) parts += "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}".trim()
        prop("ro.board.platform").takeIf { it.isNotEmpty() }?.let { parts += it }
        if (Build.HARDWARE.isNotEmpty()) parts += Build.HARDWARE
        runCatching { File("/proc/cpuinfo").readLines().firstOrNull { it.startsWith("Hardware") }?.substringAfter(':')?.trim() }
            .getOrNull()?.takeIf { it.isNotEmpty() }?.let { parts += it }
        return parts.distinct().joinToString(" / ")
    }

    fun cpuMaxMhz(): String = (0 until Runtime.getRuntime().availableProcessors()).mapNotNull {
        runCatching { File("/sys/devices/system/cpu/cpu$it/cpufreq/cpuinfo_max_freq").readText().trim().toLong() / 1000 }.getOrNull()
    }.distinct().sorted().joinToString("/") { "$it" }.ifEmpty { "?" }

    fun ramMb(ctx: Context): Long {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        return ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.totalMem / (1024 * 1024)
    }

    fun decoders(): List<Decoder> {
        val out = ArrayList<Decoder>()
        for (info in MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos) {
            if (info.isEncoder || "video/avc" !in info.supportedTypes.map { it.lowercase() }) continue
            val caps = runCatching { info.getCapabilitiesForType("video/avc") }.getOrNull() ?: continue
            val vc = caps.videoCapabilities ?: continue
            val hw = if (Build.VERSION.SDK_INT >= 29) info.isHardwareAccelerated else null
            val ll = if (Build.VERSION.SDK_INT >= 30) caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency) else null
            val fps = runCatching { vc.getSupportedFrameRatesFor(1280, 720).upper.toInt().toString() }.getOrDefault("?")
            out += Decoder(info.name, hw, vc.supportedWidths.upper, vc.supportedHeights.upper, ll, fps)
        }
        return out
    }

    /** Best guess for the default decoder: first hardware one, else the first. */
    fun primaryDecoder(): Decoder? = decoders().let { l -> l.firstOrNull { it.hardware == true } ?: l.firstOrNull { !it.name.startsWith("OMX.google") && !it.name.startsWith("c2.android") } ?: l.firstOrNull() }

    @Suppress("DEPRECATION")
    fun displayFacts(act: Activity, immersive: Boolean): DisplayFacts {
        val wm = act.windowManager
        var w: Int
        var h: Int
        var l = 0; var t = 0; var r = 0; var b = 0
        if (Build.VERSION.SDK_INT >= 30) {
            val m = wm.maximumWindowMetrics
            w = m.bounds.width(); h = m.bounds.height()
            val types = if (immersive) WindowInsets.Type.displayCutout() else WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            val ins = m.windowInsets.getInsetsIgnoringVisibility(types)
            l = ins.left; t = ins.top; r = ins.right; b = ins.bottom
        } else {
            val dm = DisplayMetrics()
            wm.defaultDisplay.getRealMetrics(dm)
            w = dm.widthPixels; h = dm.heightPixels
            if (!immersive) {
                val res = act.resources
                val sb = res.getIdentifier("status_bar_height", "dimen", "android").let { if (it > 0) res.getDimensionPixelSize(it) else 0 }
                val nb = res.getIdentifier("navigation_bar_height_landscape", "dimen", "android").let { if (it > 0) res.getDimensionPixelSize(it) else 0 }
                t = sb; b = nb
            }
        }
        val dec = primaryDecoder()
        val rate = act.windowManager.defaultDisplay.refreshRate
        return DisplayFacts(w, h, act.resources.displayMetrics.densityDpi, rate, l, t, r, b,
            dec?.maxW ?: 0, dec?.maxH ?: 0, app.neokit.ui.Glass.isWeakDevice(act))
    }

    @Suppress("DEPRECATION")
    fun text(act: Activity): String {
        val sb = StringBuilder()
        fun line(k: String, v: Any?) { sb.append(k.padEnd(22)).append(": ").append(v).append('\n') }
        sb.append("== NeoKit ${BuildConfigShim.versionName(act)} ==\n")
        line("Android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        line("Hersteller/Modell", "${Build.MANUFACTURER} / ${Build.MODEL} (${Build.DEVICE})")
        line("Produkt/Board", "${Build.PRODUCT} / ${Build.BOARD}")
        line("Build", Build.DISPLAY)
        line("Fingerprint", Build.FINGERPRINT)
        line("SoC", soc())
        line("ABI", Build.SUPPORTED_ABIS.joinToString())
        line("CPU-Kerne", "${Runtime.getRuntime().availableProcessors()} @ ${cpuMaxMhz()} MHz")
        line("RAM", "${ramMb(act)} MB" + if ((act.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).isLowRamDevice) " (low-RAM)" else "")
        line("Kernel", System.getProperty("os.version"))
        line("Native-Bibliothek", if (NativeLink.loaded) "geladen" else "FEHLT")
        val dm = DisplayMetrics().also { act.windowManager.defaultDisplay.getRealMetrics(it) }
        line("Display (real)", "${dm.widthPixels} x ${dm.heightPixels} px")
        line("Dichte", "${dm.densityDpi} dpi (xdpi ${dm.xdpi.toInt()}, ydpi ${dm.ydpi.toInt()}, scale ${dm.density})")
        val inches = Math.hypot(dm.widthPixels / dm.xdpi.toDouble(), dm.heightPixels / dm.ydpi.toDouble())
        line("Diagonale (laut xdpi)", "%.1f\"".format(inches))
        line("Bildrate", "%.1f Hz".format(act.windowManager.defaultDisplay.refreshRate))
        val f = displayFacts(act, false)
        line("Systemleisten", "L${f.insetLeft} O${f.insetTop} R${f.insetRight} U${f.insetBottom} px")
        line("Breite in dp", "${dm.widthPixels * 160 / dm.densityDpi} x ${dm.heightPixels * 160 / dm.densityDpi} dp")
        sb.append("\n-- H.264-Decoder --\n")
        decoders().forEach { d ->
            sb.append("  ${d.name}  hw=${d.hardware ?: "?"}  max ${d.maxW}x${d.maxH}  720p-fps<=${d.fps720}  lowLatency=${d.lowLatency ?: "?"}\n")
        }
        sb.append("\n-- Audio --\n")
        val am = act.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        line("Ausgabe-Rate", am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE))
        line("Frames/Puffer", am.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER))
        val pm = act.packageManager
        line("Low-Latency-Audio", pm.hasSystemFeature(PackageManager.FEATURE_AUDIO_LOW_LATENCY))
        line("Pro-Audio", pm.hasSystemFeature(PackageManager.FEATURE_AUDIO_PRO))
        line("AAudio", if (Build.VERSION.SDK_INT >= 28) "ja (mit Usage)" else if (Build.VERSION.SDK_INT >= 26) "ja (ohne Usage -> AudioTrack)" else "nein")
        line("Mikrofon", pm.hasSystemFeature(PackageManager.FEATURE_MICROPHONE))
        line("Mikro-Effekte", MicCapture.effectsAvailable())
        sb.append("\n-- Sensoren/USB --\n")
        val sm = act.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        line("Lichtsensor", sm.getDefaultSensor(Sensor.TYPE_LIGHT)?.name ?: "nein")
        line("USB-Host", pm.hasSystemFeature(PackageManager.FEATURE_USB_HOST))
        val usb = act.getSystemService(Context.USB_SERVICE) as UsbManager
        if (usb.deviceList.isEmpty()) sb.append("  (keine USB-Geräte)\n")
        usb.deviceList.values.forEach { d ->
            sb.append("  %04x:%04x %s %s (Klasse %d, %d Interfaces)\n".format(d.vendorId, d.productId,
                d.manufacturerName ?: "", d.productName ?: "", d.deviceClass, d.interfaceCount))
        }
        return sb.toString()
    }
}
