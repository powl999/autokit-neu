package app.neokit.logic

import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.tan

/**
 * Sunrise, sunset and civil twilight, offline from position and date (NOAA solar position
 * equations, Meeus). Accurate to about a minute at mid latitudes. Times in epoch ms (UTC).
 */
object SunCalc {
    /** One day's events; null where the sun does not cross the angle (polar day/night). */
    data class Day(val civilDawn: Long?, val sunrise: Long?, val sunset: Long?, val civilDusk: Long?)

    private const val ZENITH_RISE = 90.833   // refraction + sun radius
    private const val ZENITH_CIVIL = 96.0

    fun day(date: LocalDate, lat: Double, lon: Double): Day {
        val midnight = date.atStartOfDay().toEpochSecond(ZoneOffset.UTC) * 1000
        return Day(
            event(midnight, lat, lon, ZENITH_CIVIL, rising = true),
            event(midnight, lat, lon, ZENITH_RISE, rising = true),
            event(midnight, lat, lon, ZENITH_RISE, rising = false),
            event(midnight, lat, lon, ZENITH_CIVIL, rising = false),
        )
    }

    private fun rad(d: Double) = Math.toRadians(d)
    private fun deg(r: Double) = Math.toDegrees(r)

    /** Two passes: first estimate at noon, then the solar values at the estimated time. */
    private fun event(midnightMs: Long, lat: Double, lon: Double, zenith: Double, rising: Boolean): Long? {
        var minutes = 720.0
        repeat(2) {
            val jd = midnightMs / 86_400_000.0 + 2440587.5 + minutes / 1440.0
            val m = minutesUtc(jd, lat, lon, zenith, rising) ?: return null
            minutes = m
        }
        return midnightMs + (minutes * 60_000).toLong()
    }

    private fun minutesUtc(jd: Double, lat: Double, lon: Double, zenith: Double, rising: Boolean): Double? {
        val t = (jd - 2451545.0) / 36525.0
        val l0 = (280.46646 + t * (36000.76983 + t * 0.0003032)).let { it - 360.0 * floor(it / 360.0) }
        val m = 357.52911 + t * (35999.05029 - 0.0001537 * t)
        val e = 0.016708634 - t * (0.000042037 + 0.0000001267 * t)
        val c = sin(rad(m)) * (1.914602 - t * (0.004817 + 0.000014 * t)) +
            sin(rad(2 * m)) * (0.019993 - 0.000101 * t) + sin(rad(3 * m)) * 0.000289
        val omega = 125.04 - 1934.136 * t
        val appLong = l0 + c - 0.00569 - 0.00478 * sin(rad(omega))
        val meanObliq = 23.0 + (26.0 + (21.448 - t * (46.815 + t * (0.00059 - t * 0.001813))) / 60.0) / 60.0
        val obliq = meanObliq + 0.00256 * cos(rad(omega))
        val decl = deg(asin(sin(rad(obliq)) * sin(rad(appLong))))
        val y = tan(rad(obliq / 2)).let { it * it }
        val eqTime = 4 * deg(y * sin(2 * rad(l0)) - 2 * e * sin(rad(m)) + 4 * e * y * sin(rad(m)) * cos(2 * rad(l0)) -
            0.5 * y * y * sin(4 * rad(l0)) - 1.25 * e * e * sin(2 * rad(m)))
        val cosHa = cos(rad(zenith)) / (cos(rad(lat)) * cos(rad(decl))) - tan(rad(lat)) * tan(rad(decl))
        if (cosHa < -1 || cosHa > 1) return null
        val ha = deg(acos(cosHa))
        val noon = 720 - 4 * lon - eqTime
        return if (rising) noon - 4 * ha else noon + 4 * ha
    }
}

/**
 * Day/night blend from the sun: 0 = day, 1 = night, a smooth ramp through civil twilight
 * (sunset → civil dusk, civil dawn → sunrise). [offsetMin] moves all events (later = positive).
 * Without a position the caller gives fixed day/night start times, ramped over [fallbackRampMin].
 */
class Dimmer(private val offsetMin: Int = 0, private val fallbackRampMin: Int = 30) {
    /** Night share at [now] from the sun at [lat]/[lon], or null when the position is unknown. */
    fun nightness(now: Long, lat: Double?, lon: Double?, zone: java.time.ZoneId, dayStartMin: Int, nightStartMin: Int): Float {
        if (lat == null || lon == null) return byClock(now, zone, dayStartMin, nightStartMin)
        val date = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        // events of yesterday, today and tomorrow: the ramps may cross midnight UTC
        for (d in listOf(date, date.minusDays(1), date.plusDays(1))) {
            val s = SunCalc.day(d, lat, lon)
            val off = offsetMin * 60_000L
            val dawn = s.civilDawn?.plus(off); val rise = s.sunrise?.plus(off)
            val set = s.sunset?.plus(off); val dusk = s.civilDusk?.plus(off)
            if (rise == null || set == null) {
                // polar: sun never rises/sets this day
                if (d == date) return if (SunCalc.day(d, lat, lon).let { it.sunrise == null && isPolarDay(d, lat, lon) }) 0f else 1f
                continue
            }
            val dawnT = dawn ?: (rise - 40 * 60_000L)
            val duskT = dusk ?: (set + 40 * 60_000L)
            if (now in dawnT until rise) return smooth(1f - (now - dawnT).toFloat() / (rise - dawnT))
            if (now in rise until set) return 0f
            if (now in set until duskT) return smooth((now - set).toFloat() / (duskT - set))
        }
        return 1f
    }

    private fun isPolarDay(d: LocalDate, lat: Double, lon: Double): Boolean {
        // at local noon: is the sun above the horizon? (summer at high latitude)
        val summerNorth = d.monthValue in 4..9
        return (lat > 0) == summerNorth
    }

    private fun byClock(now: Long, zone: java.time.ZoneId, dayStart: Int, nightStart: Int): Float {
        val t = java.time.Instant.ofEpochMilli(now).atZone(zone)
        val min = t.hour * 60 + t.minute + t.second / 60f + offsetMin
        fun dist(a: Float, b: Int) = ((a - b) % 1440 + 1440) % 1440          // minutes since b
        val r = fallbackRampMin.toFloat()
        val sinceDay = dist(min, dayStart); val sinceNight = dist(min, nightStart)
        return when {
            sinceDay < r -> smooth(1f - sinceDay / r)                          // morning ramp
            sinceNight < r -> smooth(sinceNight / r)                           // evening ramp
            sinceDay < sinceNight -> 0f                                        // last start was day
            else -> 1f
        }
    }

    companion object {
        fun smooth(x: Float): Float { val c = x.coerceIn(0f, 1f); return c * c * (3 - 2 * c) }

        /** Brightness 0..255 between the day and night levels. */
        fun brightness(nightness: Float, day: Int, night: Int): Int = (day + (night - day) * nightness).toInt().coerceIn(1, 255)

        /** Theme flips at the middle of the twilight ramp. */
        fun isNight(nightness: Float) = nightness >= 0.5f
    }
}

/** Manual day/night override that holds until the automatic value flips the next time. */
class NightOverride {
    private var forced: Boolean? = null
    private var autoAtSet: Boolean? = null

    fun set(night: Boolean, autoNow: Boolean) { forced = night; autoAtSet = autoNow }

    /** Effective value; the override ends as soon as the automatic value changes. */
    fun apply(autoNow: Boolean): Boolean {
        val f = forced ?: return autoNow
        if (autoNow != autoAtSet) { forced = null; autoAtSet = null; return autoNow }
        return f
    }

    val active get() = forced != null
}
