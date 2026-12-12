package app.neokit.core

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * GPS speed and trip values for the launcher (speed readout, speedometer page). Updates come from
 * the system's GPS provider on the main thread; UI pages read the fields while they are visible.
 * Only runs while started (home screen visible and location permission granted).
 */
object GpsMeter {
    /** Below this a fix counts as current (no drift shown when driving through a tunnel). */
    private const val FRESH_MS = 5_000L

    @Volatile var speedKmh = -1f          // -1 = no current fix
    @Volatile var bearing = -1            // degrees, -1 = standing still / unknown
    @Volatile var altitudeM = Float.NaN
    @Volatile var accuracyM = -1f
    @Volatile var satellites = 0          // satellites used in the last fix
    @Volatile var lastFixAgeMs = -1L      // -1 = no fix since start
    var tripKm = 0.0; private set
    var maxKmh = 0; private set
    private var tripMs = 0L               // time with a current fix (for the average)
    private var lastFix: Location? = null
    private var started = false
    private var lastFreshAt = 0L
    private val main = Handler(Looper.getMainLooper())
    private lateinit var ctx: Context

    fun hasPermission(c: Context) = c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED

    /** Needs the location permission; false if it is missing or the device has no GPS. */
    fun start(c: Context): Boolean {
        if (started) return true
        if (c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return false
        val lm = c.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        if (!lm.allProviders.contains(LocationManager.GPS_PROVIDER)) return false
        ctx = c.applicationContext
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 500L, 0f, listener)
            lm.registerGnssStatusCallback(gnss)
        } catch (e: Exception) {
            AppLog.w("gps", "cannot start", e)
            return false
        }
        started = true
        main.post(tick)
        return true
    }

    fun stop() {
        if (!started) return
        started = false
        main.removeCallbacks(tick)
        runCatching { (ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager).apply {
            removeUpdates(listener)
            unregisterGnssStatusCallback(gnss)
        } }
    }

    fun resetTrip() { tripKm = 0.0; tripMs = 0; maxKmh = 0 }

    /** Average speed over the trip while GPS was current. */
    fun avgKmh(): Int = if (tripMs < 10_000) 0 else (tripKm / (tripMs / 3_600_000.0)).toInt()

    fun hasFix() = speedKmh >= 0

    private val tick = object : Runnable {
        override fun run() {
            if (!started) return
            val fresh = lastFix != null && SystemClock.elapsedRealtime() - lastFreshAt <= FRESH_MS
            if (!fresh && speedKmh >= 0) { speedKmh = -1f; bearing = -1 }
            lastFixAgeMs = if (lastFix == null) -1L else SystemClock.elapsedRealtime() - lastFreshAt
            main.postDelayed(this, 1_000)
        }
    }

    private val listener = object : LocationListener {
        override fun onLocationChanged(l: Location) {
            if (!l.provider.equals(LocationManager.GPS_PROVIDER)) return
            val now = SystemClock.elapsedRealtime()
            if (lastFix != null && lastFix!!.elapsedRealtimeNanos < l.elapsedRealtimeNanos) {
                val d = l.distanceTo(lastFix!!)
                if (d in 1f..200f) { tripKm += d / 1000.0; tripMs += (l.elapsedRealtimeNanos - lastFix!!.elapsedRealtimeNanos) / 1_000_000 }
            }
            lastFix = l
            lastFreshAt = now
            if (l.hasSpeed()) speedKmh = l.speed * 3.6f
            bearing = if (l.hasBearing() && l.hasSpeed() && l.speed > 1.5f) l.bearing.toInt() else -1
            altitudeM = if (l.hasAltitude()) l.altitude.toFloat() else Float.NaN
            accuracyM = if (l.hasAccuracy()) l.accuracy else -1f
            if (speedKmh > maxKmh) maxKmh = speedKmh.toInt()
        }

        @Deprecated("Deprecated in Java") override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    private val gnss = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(s: GnssStatus) {
            var n = 0
            for (i in 0 until s.satelliteCount) if (s.usedInFix(i)) n++
            satellites = n
        }
    }
}
