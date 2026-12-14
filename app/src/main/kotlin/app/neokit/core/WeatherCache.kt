package app.neokit.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.AtomicFile
import app.neokit.bridge.Json
import app.neokit.bridge.Weather
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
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

/** Open-Meteo forecast API (free for non-commercial use, no key, data CC BY 4.0). */
object OpenMeteo {
    fun url(lat: Double, lon: Double) = "https://api.open-meteo.com/v1/forecast?latitude=%.2f&longitude=%.2f".format(java.util.Locale.ROOT, lat, lon) +
        "&current=temperature_2m,weather_code,wind_speed_10m,is_day&hourly=temperature_2m,weather_code,precipitation_probability" +
        "&forecast_hours=8&timezone=UTC&timeformat=unixtime"

    fun fetch(lat: Double, lon: Double): Weather {
        val c = URL(url(lat, lon)).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 8000
        c.setRequestProperty("User-Agent", "NeoKit (private)")
        try {
            if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode}")
            return parse(c.inputStream.bufferedReader().readText(), System.currentTimeMillis())
        } finally { c.disconnect() }
    }

    @Suppress("UNCHECKED_CAST")
    fun parse(text: String, at: Long): Weather {
        val m = Json.parse(text) as Map<String, Any?>
        val cur = m["current"] as Map<String, Any?>
        val h = m["hourly"] as Map<String, Any?>
        val times = h["time"] as List<Any?>
        val temps = h["temperature_2m"] as List<Any?>
        val codes = h["weather_code"] as List<Any?>
        val rain = h["precipitation_probability"] as? List<Any?>
        val hours = times.indices.map { i ->
            Weather.Hour((times[i] as Number).toLong() * 1000, (temps[i] as? Number)?.toDouble() ?: 0.0,
                (codes[i] as? Number)?.toInt() ?: -1, (rain?.getOrNull(i) as? Number)?.toInt() ?: 0)
        }
        return Weather(at, (cur["temperature_2m"] as Number).toDouble(), (cur["weather_code"] as Number).toInt(),
            (cur["wind_speed_10m"] as? Number)?.toDouble() ?: 0.0, ((cur["is_day"] as? Number)?.toInt() ?: 1) == 1, hours)
    }
}
