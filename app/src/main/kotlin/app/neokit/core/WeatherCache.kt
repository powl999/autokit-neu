package app.neokit.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.AtomicFile
import app.neokit.bridge.Json
import app.neokit.bridge.Weather
import app.neokit.bridge.OpenMeteo
import java.io.File
import java.util.concurrent.Executors

/**
 * Last known weather, written atomically to a file. Filled by the phone bridge (Phase 11) or, if the
 * radio itself has internet, fetched directly from Open-Meteo. Widgets only read from here.
 */
object WeatherCache {
    private lateinit var file: AtomicFile
    @Volatile var weather: Weather? = null; private set
    @Volatile var via = ""; private set          // "Handy" or "Internet"
    @Volatile var lastError = ""; private set
    private val io = Executors.newSingleThreadExecutor { Thread(it, "neokit-weather") }
    private var lastTry = 0L

    fun init(ctx: Context) {
        file = AtomicFile(File(ctx.filesDir, "weather.json"))
        io.execute {
            runCatching {
                @Suppress("UNCHECKED_CAST")
                val m = Json.parse(String(file.readFully())) as Map<String, Any?>
                weather = Weather.from(m); via = m["via"] as? String ?: ""
            }
        }
    }

    fun store(w: Weather, source: String) {
        weather = w; via = source; lastError = ""
        io.execute {
            val out = runCatching { file.startWrite() }.getOrNull() ?: return@execute
            try { out.write(Json.write(w.toMap() + ("via" to source)).toByteArray()); file.finishWrite(out) } catch (e: Exception) { file.failWrite(out) }
        }
    }

    /** Validated internet connection on this device (not just "a network"). */
    fun hasInternet(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /** Direct fetch (only if the radio has internet, at most every 30 min, coarse position). */
    fun refreshDirect(ctx: Context, enabled: Boolean) {
        if (!enabled) return
        val now = System.currentTimeMillis()
        val w = weather
        if (w != null && now - w.at < 30 * 60_000) return
        if (now - lastTry < 10 * 60_000) return
        if (!hasInternet(ctx)) { lastError = "keine Internetverbindung am Radio"; return }
        val lat = GpsMeter.lastLat ?: run { lastError = "keine Position"; return }
        val lon = GpsMeter.lastLon ?: return
        lastTry = now
        io.execute {
            try {
                store(OpenMeteo.fetch(lat, lon), "Internet")
            } catch (e: Exception) { lastError = "Abruf fehlgeschlagen: ${e.javaClass.simpleName}" }
        }
    }
}

