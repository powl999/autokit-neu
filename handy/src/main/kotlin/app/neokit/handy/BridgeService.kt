package app.neokit.handy

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import app.neokit.bridge.Bridge
import app.neokit.bridge.BridgeLink
import app.neokit.bridge.Json
import app.neokit.bridge.Msg
import app.neokit.bridge.OpenMeteo
import app.neokit.bridge.Weather
import app.neokit.bridge.num

/**
 * Foreground service holding the bridge to the radio. Weather is fetched only while the radio is
 * connected: on a new position, every 20 min, or after > 10 km. The radio sends a coarse position
 * (≈1 km); the phone's own last location is used only if Paul switches it on.
 */
class BridgeService : Service() {
    companion object {
        @Volatile var instance: BridgeService? = null; private set
        const val CHANNEL = "bridge"

        fun start(ctx: Context, why: String) {
            if (!Prefs(ctx).enabled) return
            BLog.i("Dienst-Start: $why")
            runCatching {
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(Intent(ctx, BridgeService::class.java))
                else ctx.startService(Intent(ctx, BridgeService::class.java))
            }.onFailure { BLog.i("Start nicht erlaubt: ${it.javaClass.simpleName}") }
        }
        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, BridgeService::class.java)) }
    }

    lateinit var prefs: Prefs; private set
    lateinit var client: Client; private set
    private val worker = HandlerThread("bridge-work").apply { start() }
    private val h = Handler(worker.looper)
    @Volatile var weatherInfo = "—"; private set
    @Volatile var lastPositionAt = 0L; private set
    private var lat = Double.NaN; private var lon = Double.NaN
    private var fetchLat = Double.NaN; private var fetchLon = Double.NaN
    private var fetchedAt = 0L
    private var lastStatusAt = 0L
    /** Makes the radio's connections (only after the radio asked and Paul allowed sharing). */
    val relay = app.neokit.net.Relay({ b -> client.sendBin(b) }, ::dnsServers)
    @Volatile var radioWantsNet = false; private set

    private fun dnsServers(): List<java.net.InetAddress> {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return emptyList()
        return cm.activeNetwork?.let { cm.getLinkProperties(it)?.dnsServers }.orEmpty()
    }

    /** Answer the radio's internet request with the current switch. */
    fun answerNet() {
        val ok = prefs.shareNet && radioWantsNet
        client.onBinary = if (ok) relay::onFrame else null
        if (!ok) relay.reset()
        client.link?.sendData(Bridge.T.NET, mapOf("ok" to ok, "why" to if (prefs.shareNet) "" else "am Handy ausgeschaltet"))
        BLog.i("Internet fürs Radio: ${if (ok) "geteilt" else "nicht geteilt"}")
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = Prefs(this)
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CHANNEL, "Brücke zum Radio", NotificationManager.IMPORTANCE_LOW))
        val n = notification("startet …")
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE) else startForeground(1, n)
        client = Client(this, prefs, object : BridgeLink.Events {
            override fun ready(peerId: String, peerName: String) { h.post { onReady() } }
            override fun message(m: Msg) { h.post { onMessage(m) } }
            override fun closed(reason: String) { radioWantsNet = false; client.onBinary = null; relay.reset(); h.post { update() } }
        })
        client.start()
        h.post(tick)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int { client.wake(); return START_STICKY }

    override fun onDestroy() {
        client.stop(); h.removeCallbacksAndMessages(null); worker.quitSafely(); instance = null
        super.onDestroy()
    }

    private val tick = object : Runnable {
        override fun run() {
            update()
            if (client.ready) {
                val now = System.currentTimeMillis()
                if (now - lastStatusAt > 5 * 60_000) sendStatus()
                maybeFetch(false)
                // no position from the radio for 2 min: optionally the phone's own last location
                if (lastPositionAt == 0L && prefs.phoneLocation && now - client.stats.readySince > 120_000) phoneLocation()?.let { usePosition(it.latitude, it.longitude, "Handy") }
            }
            h.postDelayed(this, 15_000)
        }
    }

    private fun onReady() {
        BLog.i("Brücke bereit")
        sendStatus()
        // fresh weather from before the reconnect is sent again right away
        runCatching {
            @Suppress("UNCHECKED_CAST")
            val w = Weather.from(Json.parse(prefs.lastWeather) as Map<String, Any?>)
            if (w != null && System.currentTimeMillis() - w.at < 30 * 60_000) client.link?.sendData(Bridge.T.WEATHER, w.toMap())
        }
        update()
    }

    private fun onMessage(m: Msg) {
        when (m.type) {
            Bridge.T.POSITION -> {
                val la = m.data.num("lat"); val lo = m.data.num("lon")
                if (la != null && lo != null && la in -90.0..90.0 && lo in -180.0..180.0) usePosition(la, lo, "Radio")
            }
            Bridge.T.ERROR -> BLog.i("Radio meldet: ${m.data["msg"]}")
            Bridge.T.NET -> { radioWantsNet = m.data["on"] == true; answerNet() }
            else -> BLog.i("unbekannter Typ ignoriert: ${m.type.take(30)}")
        }
    }

    private fun usePosition(la: Double, lo: Double, from: String) {
        lat = la; lon = lo; lastPositionAt = System.currentTimeMillis()
        BLog.i("Position erhalten ($from, grob)")
        maybeFetch(false)
    }

    /** Fetch if: never, older than 20 min, moved > 10 km – or forced (test button). */
    fun maybeFetch(force: Boolean) {
        if (!prefs.weather || lat.isNaN() || !client.ready) return
        val now = System.currentTimeMillis()
        val moved = if (fetchLat.isNaN()) Float.MAX_VALUE else FloatArray(1).also { Location.distanceBetween(fetchLat, fetchLon, lat, lon, it) }[0]
        if (!force && now - fetchedAt < 20 * 60_000 && moved < 10_000) return
        if (!force && now - fetchedAt < 60_000) return
        fetchedAt = now; fetchLat = lat; fetchLon = lon
        try {
            val w = OpenMeteo.fetch(lat, lon)
            prefs.lastWeather = Json.write(w.toMap())
            val ok = client.link?.sendData(Bridge.T.WEATHER, w.toMap()) == true
            weatherInfo = "%.0f °C, %s – %s".format(w.tempC, Weather.text(w.code), if (ok) "gesendet" else "nicht gesendet")
            BLog.i("Wetter abgerufen und ${if (ok) "gesendet" else "NICHT gesendet"}")
        } catch (e: Exception) {
            weatherInfo = "Abruf fehlgeschlagen (${e.javaClass.simpleName})"
            BLog.i(weatherInfo)
        }
        update()
    }

    fun sendStatus() {
        lastStatusAt = System.currentTimeMillis()
        val bm = getSystemService(BatteryManager::class.java)
        val cm = getSystemService(ConnectivityManager::class.java)
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val net = when {
            caps == null -> "kein Netz"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WLAN"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobilfunk"
            else -> "anderes"
        }
        client.link?.sendData(Bridge.T.PHONE_STATUS, mapOf(
            "battery" to bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
            "charging" to (bm?.isCharging ?: false), "net" to net,
            "android" to Build.VERSION.RELEASE, "app" to "0.1.0"))
    }

    /** Button "Testdaten senden": fixed, clearly marked weather and a status. */
    fun sendTestData(): Boolean {
        val now = System.currentTimeMillis()
        val w = Weather(now, 12.5, 2, 9.0, true, List(4) { Weather.Hour(now + (it + 1) * 3_600_000L, 12.5 + it, 3, 10 * it) }, "Testdaten")
        sendStatus()
        return client.link?.sendData(Bridge.T.WEATHER, w.toMap()) == true
    }

    private fun phoneLocation(): Location? {
        if (checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return null
        val lm = getSystemService(LocationManager::class.java) ?: return null
        return runCatching { lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) ?: lm.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER) }.getOrNull()
    }

    private fun update() {
        getSystemService(NotificationManager::class.java).notify(1, notification(client.state))
    }

    private fun notification(text: String): Notification {
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else @Suppress("DEPRECATION") Notification.Builder(this)
        return b.setSmallIcon(android.R.drawable.stat_sys_data_bluetooth).setContentTitle("Radio-Brücke").setContentText(text)
            .setContentIntent(pi).setOngoing(true).build()
    }
}
