package app.neokit.ui

import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import app.neokit.core.AppLog
import app.neokit.core.Settings
import java.util.Calendar
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Day/night decision: manual, system ui mode, light sensor (event driven, with hysteresis) or clock
 * (one timer to the next switch time, no polling). Listeners get the new value on the main thread.
 */
object Night {
    @Volatile var isNight = false
        private set
    var activeSource = "time"
        private set
    private lateinit var ctx: Context
    private lateinit var settings: Settings
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<(Boolean) -> Unit>()
    private var sensorOn = false
    private var lux = -1f
    private var pendingSensorNight: Boolean? = null
    private var manualOverride: Boolean? = null

    fun init(c: Context, s: Settings) {
        ctx = c.applicationContext
        settings = s
        ctx.registerComponentCallbacks(object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) { if (activeSource == "system") evaluate() }
            @Deprecated("Deprecated in Java") override fun onLowMemory() {}
        })
        evaluate()
    }

    fun addListener(l: (Boolean) -> Unit) = listeners.add(l)
    fun removeListener(l: (Boolean) -> Unit) = listeners.remove(l)

    fun hasLightSensor(): Boolean =
        (ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager).getDefaultSensor(Sensor.TYPE_LIGHT) != null

    /** Key action: flip until the next automatic change. */
    fun toggleManual() {
        manualOverride = !isNight
        set(manualOverride!!, "manual")
    }

    fun evaluate() {
        main.removeCallbacks(timeTick)
        when (settings.themeMode) {
            "day" -> { stopSensor(); set(false, "fixed") }
            "night" -> { stopSensor(); set(true, "fixed") }
            else -> {
                manualOverride?.let { set(it, "manual"); return }
                val src = when (settings.nightSource) {
                    "auto" -> if (hasLightSensor()) "sensor" else "time"
                    else -> settings.nightSource
                }
                activeSource = src
                when (src) {
                    "system" -> { stopSensor(); set(systemNight(), src) }
                    "sensor" -> if (hasLightSensor()) startSensor() else { activeSource = "time"; byTime() }
                    else -> { stopSensor(); byTime() }
                }
            }
        }
    }

    private fun systemNight() =
        (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun byTime() {
        val c = Calendar.getInstance()
        val now = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
        val day = settings.dayStartMin
        val night = settings.nightStartMin
        val isDay = if (day < night) now in day until night else !(now in night until day)
        set(!isDay, "time")
        val next = if (isDay) night else day
        var mins = (next - now + 24 * 60) % (24 * 60)
        if (mins == 0) mins = 24 * 60
        val secIntoMinute = c.get(Calendar.SECOND)
        main.postDelayed(timeTick, mins * 60_000L - secIntoMinute * 1000L + 500)
    }

    private val timeTick = Runnable { manualOverride = null; evaluate() }

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            lux = e.values[0]
            val want = when {
                lux < 8f -> true
                lux > 40f -> false
                else -> return  // hysteresis band
            }
            if (want == isNight) { pendingSensorNight = null; main.removeCallbacks(sensorCommit); return }
            if (pendingSensorNight != want) {
                pendingSensorNight = want
                main.removeCallbacks(sensorCommit)
                main.postDelayed(sensorCommit, 8_000)  // ignore tunnels/shadows shorter than 8 s
            }
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }
    private val sensorCommit = Runnable { pendingSensorNight?.let { manualOverride = null; set(it, "sensor") } }

    private fun startSensor() {
        if (sensorOn) return
        val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val s = sm.getDefaultSensor(Sensor.TYPE_LIGHT) ?: return
        sensorOn = sm.registerListener(sensorListener, s, SensorManager.SENSOR_DELAY_NORMAL, main)
    }

    private fun stopSensor() {
        if (!sensorOn) return
        (ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager).unregisterListener(sensorListener)
        sensorOn = false
    }

    fun lux() = lux

    private fun set(night: Boolean, source: String) {
        activeSource = source
        if (night == isNight) return
        isNight = night
        AppLog.i("night", "night=$night via $source")
        main.post { listeners.forEach { it(night) } }
    }
}
