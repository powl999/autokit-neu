package app.neokit.bridge

import java.net.HttpURLConnection
import java.net.URL

/** Open-Meteo forecast API: free for non-commercial use without key (< 10 000 calls/day), data CC BY 4.0 – credit "Open-Meteo.com" next to the data. Shared with the phone app. */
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
