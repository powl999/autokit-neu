package app.neokit.core

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import app.neokit.obd.ConnectPath
import app.neokit.obd.ElmTimeout
import app.neokit.obd.ElmTransport
import app.neokit.obd.FuelModel
import app.neokit.obd.MockElm327
import app.neokit.obd.ObdSession
import app.neokit.obd.Pid
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID

/**
 * OBD2 live data from an ELM327 adapter (Bluetooth SPP, WLAN or the built-in simulator). Runs the
 * [ObdSession] on its own thread while enabled; the UI only reads [values] and [state].
 */
object ObdManager {
    private lateinit var ctx: Context
    private lateinit var settings: Settings
    private var session: ObdSession? = null
    @Volatile var values: Map<Pid, Float> = emptyMap(); private set
    @Volatile var state = ObdSession.State.STOPPED; private set
    @Volatile var detail = ""; private set
    /** Average consumption over the last minutes of driving (l/100 km), from OBD; null = none. */
    @Volatile var avgL100: Float? = null; private set
    private var fuelLitres = 0.0
    private var fuelKm = 0.0
    private var lastAt = 0L
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    fun init(c: Context, s: Settings) { ctx = c.applicationContext; settings = s; if (s.obdEnabled) start() }

    fun observe(l: () -> Unit): () -> Unit { listeners += l; return { listeners -= l } }

    val connected get() = state == ObdSession.State.RUNNING
    fun session() = session

    /** Values on screen until this time: poll fast (250 ms rounds), else slow (1 s, enough for trip and consumption). */
    @Volatile private var fastUntil = 0L
    fun onScreen() { fastUntil = android.os.SystemClock.uptimeMillis() + 3000 }
    fun fuel() = FuelModel(settings.fuelDiesel, settings.engineLitres)

    fun hasBtPermission(c: Context) = Build.VERSION.SDK_INT < 31 ||
        c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    fun start() {
        stop()
        val s = ObdSession({ transport() }, object : ObdSession.Listener {
            override fun state(s: ObdSession.State, detail: String) {
                state = s; this@ObdManager.detail = detail
                AppLog.i("obd", "$s $detail")
                listeners.forEach { it() }
            }
            override fun values(v: Map<Pid, Float>) {
                values = v
                session?.minRoundMs = if (android.os.SystemClock.uptimeMillis() < fastUntil) 250L else 1000L
                // simulator values never count into the real trips
                val sim = settings.obdTransport == "mock"
                DriveData.simActive = sim
                v[Pid.SPEED]?.let { DriveData.obd(it, sim) }
                consumption(v)
            }
            override fun log(line: String) { if (AppLog.verbose) AppLog.d("obd", line) }
        })
        session = s
        s.start()
    }

    fun stop() { session?.stop(); session = null; values = emptyMap(); state = ObdSession.State.STOPPED; DriveData.simActive = false }

    /** Rolling consumption: integrate litres and kilometres; halve the weight every ~10 km. */
    private fun consumption(v: Map<Pid, Float>) {
        val now = System.currentTimeMillis()
        val dt = if (lastAt == 0L) 0.0 else ((now - lastAt) / 3_600_000.0).coerceAtMost(5.0 / 3600)
        lastAt = now
        val lph = fuel().litresPerHour(v) ?: return
        val kmh = v[Pid.SPEED] ?: return
        fuelLitres += lph * dt; fuelKm += kmh * dt
        if (fuelKm > 10) { fuelLitres /= 2; fuelKm /= 2 }
        avgL100 = if (fuelKm > 1) (fuelLitres / fuelKm * 100).toFloat() else null
    }

    private fun transport(): ElmTransport = when (settings.obdTransport) {
        "bt" -> BtTransport(ctx, settings.obdAddress)
        "wifi" -> TcpTransport(settings.obdAddress.ifEmpty { "192.168.0.10:35000" })
        else -> MockElm327()
    }

    /** Text up to '>' from a stream, with a time limit (adapters answer slowly while searching the bus). */
    internal fun readPrompt(input: InputStream, timeoutMs: Long): String {
        val sb = StringBuilder()
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (input.available() > 0) {
                val c = input.read()
                if (c < 0) throw IOException("Verbindung beendet")
                if (c == '>'.code) return sb.toString()
                sb.append(c.toChar())
            } else Thread.sleep(5)
        }
        throw ElmTimeout("keine Antwort in $timeoutMs ms")
    }

    /** ELM327 over Bluetooth Classic serial port (adapter paired in the system settings). */
    private class BtTransport(val ctx: Context, val mac: String) : ElmTransport {
        override val name = "Bluetooth $mac"
        private var sock: BluetoothSocket? = null
        private var out: OutputStream? = null
        private var inp: InputStream? = null

        @SuppressLint("MissingPermission")
        override fun open() {
            if (!hasBtPermission(ctx)) throw IOException("Bluetooth-Berechtigung fehlt")
            val ad = ctx.getSystemService(BluetoothManager::class.java)?.adapter ?: throw IOException("kein Bluetooth")
            if (!ad.isEnabled) throw IOException("Bluetooth ist aus")
            if (mac.isEmpty()) throw IOException("kein Adapter gewählt")
            if (!android.bluetooth.BluetoothAdapter.checkBluetoothAddress(mac)) throw IOException("ungültige Adresse")
            val dev = ad.getRemoteDevice(mac)
            // Gedächtnis: der einmal funktionierende Weg zuerst, dann sicher/unsicher/Kanal 1.
            val (_, memPath) = PairMemory.recall(settings, mac)
            val paths = buildList {
                if (memPath != null) add(memPath)
                ConnectPath.entries.forEach { if (it != memPath) add(it) }
            }
            var lastErr = ""
            for (path in paths) {
                runCatching { ad.cancelDiscovery() } // Pflicht: Suche beenden vor JEDEM Verbindungsaufbau
                val s: BluetoothSocket? = when (path) {
                    ConnectPath.SECURE -> runCatching { dev.createRfcommSocketToServiceRecord(SPP) }.getOrNull()
                    ConnectPath.INSECURE -> runCatching { dev.createInsecureRfcommSocketToServiceRecord(SPP) }.getOrNull()
                    // Kanal 1 ist eine versteckte Methode; fehlt sie, geht der Weg sauber vorbei.
                    ConnectPath.CHANNEL1 -> runCatching {
                        val m = dev.javaClass.getMethod("createRfcommSocket", Int::class.javaObjectType)
                        m.invoke(dev, 1) as BluetoothSocket
                    }.getOrNull()
                }
                if (s == null) { lastErr = "${path.label}: auf dieser ROM nicht verfügbar"; AppLog.w("obd", lastErr); continue }
                var err: Throwable? = null
                val t = Thread { try { s.connect() } catch (e: Throwable) { err = e } } // Zeitgrenze: connect blockiert nicht hier
                t.isDaemon = true; t.start(); t.join(12_000)
                if (t.isAlive) { runCatching { s.close() }; lastErr = "${path.label}: Zeitüberschreitung nach 12000 ms"; AppLog.w("obd", lastErr); continue }
                err?.let {
                    lastErr = "${path.label}: ${it.javaClass.simpleName}: ${it.message ?: ""}"
                    AppLog.w("obd", "Verbindungsweg ${path.label} fehlgeschlagen: $lastErr")
                    continue
                }
                sock = s; out = s.outputStream; inp = s.inputStream
                PairMemory.remember(settings, mac, null, path.id) // den funktionierenden Weg merken
                AppLog.i("obd", "OBD verbunden über ${path.label}")
                return
            }
            throw IOException("Adapter nicht erreichbar – alle Wege fehlgeschlagen. Zuletzt: $lastErr")
        }

        override fun write(cmd: String) { (out ?: throw IOException("zu")).apply { write("$cmd\r".toByteArray()); flush() } }
        override fun readUntilPrompt(timeoutMs: Long) = readPrompt(inp ?: throw IOException("zu"), timeoutMs)
        override fun close() { runCatching { sock?.close() }; sock = null }
    }

    /** ELM327 WLAN adapters: TCP, usually 192.168.0.10:35000 on the adapter's own network. */
    private class TcpTransport(val hostPort: String) : ElmTransport {
        override val name = "WLAN $hostPort"
        private var sock: Socket? = null

        override fun open() {
            val host = hostPort.substringBefore(':'); val port = hostPort.substringAfter(':', "35000").toIntOrNull() ?: 35000
            sock = Socket().apply { connect(InetSocketAddress(host, port), 4000); soTimeout = 0 }
        }

        override fun write(cmd: String) { (sock ?: throw IOException("zu")).getOutputStream().apply { write("$cmd\r".toByteArray()); flush() } }
        override fun readUntilPrompt(timeoutMs: Long) = readPrompt((sock ?: throw IOException("zu")).getInputStream(), timeoutMs)
        override fun close() { runCatching { sock?.close() }; sock = null }
    }

    val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
}
