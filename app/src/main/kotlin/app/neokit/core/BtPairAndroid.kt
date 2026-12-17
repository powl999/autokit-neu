package app.neokit.core

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.SystemClock
import app.neokit.obd.BondState
import app.neokit.obd.BondWait
import app.neokit.obd.BtPairGateway
import app.neokit.obd.ConnectPath
import app.neokit.obd.ConnResult
import app.neokit.obd.PairDevice
import app.neokit.obd.VerifyResult
import java.util.UUID

/**
 * Android-Seite des Kopplungs-Automaten: [BtPairGateway] mit den öffentlichen
 * Bluetooth-APIs plus zwei im SDK versteckten Methoden per Reflection
 * (`removeBond`, `createRfcommSocket(int)`). Fehlt eine Methode, wird das
 * sauber gelogt und beantwortet – nie geworfen. Jede Exception landet im Log
 * (Tag „obdpair“), damit Paul die Fehler ohne adb exportieren kann.
 *
 * Koppelanfragen werden in der App beantwortet (PIN-Kandidat bzw.
 * Bestätigung), damit der Kopplungs-Dialog des Systems – der auf manchen
 * Radios „wrong code“ zeigt oder gar nicht erscheint – nicht nötig ist.
 */
object AndroidBtPair : BtPairGateway {
    private const val TAG = "obdpair"
    private val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    private lateinit var ctx: Context
    private lateinit var settings: Settings
    /** Addresses, die NeoKit gerade koppelt: nur diese bekommen eine App-Antwort. */
    private val active = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private val pendingPins = java.util.concurrent.ConcurrentHashMap<String, String>()
    private var liveSock: BluetoothSocket? = null
    private var rxRegistered = false

    fun init(c: Context, s: Settings) {
        if (this::ctx.isInitialized) return
        ctx = c.applicationContext; settings = s
        val rx = object : BroadcastReceiver() {
            @SuppressLint("MissingPermission")
            @Suppress("DEPRECATION") // getParcelableExtra/setPin sind der Standardweg auf allen Android-Versionen
            override fun onReceive(c: Context, i: Intent) {
                val dev = i.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
                AppLog.i(TAG, "Kopplungsanfrage bei ${dev.address} (NeoKit-Adresse aktiv: ${active.containsKey(dev.address)})")
                if (!active.containsKey(dev.address)) return // fremde Anfrage: nur protokollieren, nichts beantworten
                val variant = i.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, -1)
                val algo = i.getIntExtra(BluetoothDevice.EXTRA_PAIRING_ALGORITHM, -1)
                AppLog.i(TAG, "Anfrage-Details: Variant=$variant Algorithm=$algo")
                when (variant) {
                    BluetoothDevice.PAIRING_VARIANT_PIN -> {
                        val pin = pendingPins[dev.address] ?: "1234"
                        val ok = runCatching { dev.setPin(pin.toByteArray()) }.isSuccess
                        AppLog.i(TAG, "Antwort der App: PIN '$pin' gesetzt=$ok")
                    }
                    BluetoothDevice.PAIRING_VARIANT_PASSKEY_CONFIRMATION -> {
                        val ok = runCatching { dev.setPairingConfirmation(true) }.isSuccess
                        AppLog.i(TAG, "Antwort der App: Bestätigung gesendet=$ok")
                    }
                    else -> AppLog.w(TAG, "Variant $variant ohne App-Antwort möglich – System-Dialog nötig?")
                }
            }
        }
        runCatching { ctx.registerReceiver(rx, IntentFilter(BluetoothDevice.ACTION_PAIRING_REQUEST)) }
            .onFailure { AppLog.e(TAG, "Kopplungs-Receiver nicht registriert", it) }
        rxRegistered = true
    }

    private fun bt(): BluetoothAdapter? = runCatching { ctx.getSystemService(BluetoothManager::class.java)?.adapter }.getOrNull()

    private fun remote(mac: String): BluetoothDevice? {
        val ad = bt() ?: return null
        if (!BluetoothAdapter.checkBluetoothAddress(mac)) return null
        return runCatching { ad.getRemoteDevice(mac) }.getOrNull()
    }

    private fun BondState.label() = when (this) {
        BondState.NONE -> "nicht gekoppelt"
        BondState.BONDING -> "koppelt"
        BondState.BONDED -> "gekoppelt"
        BondState.UNKNOWN -> "unbekannt"
    }

    /** Vollständige Exception-Kette für den Log – nichts verschluckt. */
    private fun fullException(t: Throwable): String {
        val sb = StringBuilder(); var cur: Throwable? = t; var n = 0
        while (cur != null && n < 4) {
            if (n > 0) sb.append(" Cause: ")
            sb.append(cur.javaClass.name).append(": ").append(cur.message ?: "(ohne Meldung)")
            cur = cur.cause; n++
        }
        return sb.toString()
    }

    override fun missingPermissions(): List<String> {
        val need = if (Build.VERSION.SDK_INT >= 31)
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        return need.filter { ctx.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
    }

    override fun bluetoothOn(): Boolean = bt()?.isEnabled == true

    override fun locationOn(): Boolean = runCatching {
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return@runCatching false
        lm.isProviderEnabled(LocationManager.GPS_PROVIDER) || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }.getOrDefault(false)

    override fun discovering(): Boolean = runCatching { bt()?.isDiscovering == true }.getOrDefault(false)

    override fun cancelDiscovery() {
        val ok = runCatching { bt()?.cancelDiscovery() }.isSuccess
        AppLog.i(TAG, "cancelDiscovery: ${if (ok) "Suche beendet" else "nicht möglich (kein Adapter oder Permission)"}")
    }

    @SuppressLint("MissingPermission")
    override fun devices(): List<PairDevice> {
        val out = mutableListOf<PairDevice>()
        runCatching { bt()?.bondedDevices }.getOrNull()?.forEach { d ->
            // getName() wirft ohne BLUETOOTH_CONNECT – deshalb runCatching, nie verschluckt nur.
            val name = runCatching { d.name }.getOrNull() ?: "?"
            val cls = runCatching { d.bluetoothClass?.majorDeviceClass }.getOrNull()
            out += PairDevice(d.address, name, true, cls)
        }
        out += PairRegistry.known().filterNot { p -> out.any { it.address == p.address } }
        return out
    }

    override fun bondState(address: String): BondState {
        val st = runCatching { remote(address)?.bondState }.getOrNull() ?: return BondState.UNKNOWN
        return when (st) {
            BluetoothDevice.BOND_NONE -> BondState.NONE
            BluetoothDevice.BOND_BONDING -> BondState.BONDING
            BluetoothDevice.BOND_BONDED -> BondState.BONDED
            else -> BondState.UNKNOWN
        }
    }

    @SuppressLint("MissingPermission")
    override fun createBond(address: String): Boolean {
        active[address] = true
        val dev = remote(address) ?: run { AppLog.e(TAG, "createBond: Gerät $address nicht abrufbar"); return false }
        val started = runCatching { dev.createBond() }.getOrElse { t -> AppLog.e(TAG, "createBond($address) fehlgeschlagen", t); false }
        AppLog.i(TAG, "Koppelanfrage $address gestellt: $started (Bond vorher: ${bondState(address).label()})")
        return started
    }

    @SuppressLint("MissingPermission")
    override fun offerPin(address: String, pin: String): Boolean {
        pendingPins[address] = pin; active[address] = true
        val dev = remote(address) ?: return false
        // Direktversuch (Legacy-Pairing nimmt die PIN früh); der Receiver oben
        // beantwortet die Anfrage des Stacks, falls er separat kommt.
        @Suppress("DEPRECATION") // setPin ist der einzige öffentliche Weg für Legacy-PINs
        val direct = runCatching { dev.setPin(pin.toByteArray()) }.isSuccess
        val accepted = direct || rxRegistered
        AppLog.i(TAG, "PIN '$pin' für $address übergeben: " + when {
            direct -> "direkt gesetzt"
            rxRegistered -> "Receiver antwortet auf die Anfrage"
            else -> "nicht möglich – nur System-Dialog"
        })
        return accepted
    }

    override fun waitBond(address: String, timeoutMs: Long, stuckMs: Long): BondWait {
        val start = SystemClock.elapsedRealtime()
        var prev: BondState? = null
        var phaseStart = start
        while (SystemClock.elapsedRealtime() - start < timeoutMs) {
            val st = bondState(address)
            val now = SystemClock.elapsedRealtime()
            if (st != prev) {
                AppLog.i(TAG, "Bond-Status $address: ${st.label()}")
                prev = st; phaseStart = now
            }
            when {
                st == BondState.BONDED -> return BondWait.BONDED
                prev == BondState.BONDING && st == BondState.NONE -> {
                    AppLog.w(TAG, "Kopplung $address wurde vom Stack abgelehnt (zurück zu „nicht gekoppelt“)")
                    return BondWait.NONE
                }
                st == BondState.BONDING && now - phaseStart > stuckMs -> {
                    AppLog.w(TAG, "Bond $address hängt seit ${now - phaseStart} ms – als hängend melden (Aufräumen folgt)")
                    return BondWait.STUCK
                }
                st == BondState.NONE && now - phaseStart > stuckMs -> {
                    AppLog.w(TAG, "Kein Kopplungs-Fortschritt für $address – als abgelehnt melden")
                    return BondWait.NONE
                }
            }
            Thread.sleep(250)
        }
        AppLog.w(TAG, "Bond $address: Zeitrahmen ${timeoutMs} ms erreicht ohne Abschluss")
        return BondWait.TIMEOUT
    }

    /** „Alte Kopplung löschen“ – auch von hand (Knopf in den Einstellungen). */
    override fun removeBond(address: String): Boolean {
        val dev = remote(address) ?: run { AppLog.e(TAG, "removeBond: Gerät $address nicht abrufbar"); return false }
        active.remove(address); pendingPins.remove(address)
        // Eine hängende Kopplung (BONDING) lässt removeBond scheitern und blockiert createBond und
        // jeden Socket (Pauls Radio 17.12.: "Bond vorher: koppelt", Sockets brechen nach ms ab).
        // Erst den laufenden Vorgang abbrechen.
        if (bondState(address) == BondState.BONDING) {
            val cancelled = runCatching { dev.javaClass.getMethod("cancelBondProcess").invoke(dev) as Boolean }
                .getOrElse { t -> AppLog.w(TAG, "cancelBondProcess($address) nicht möglich: ${t.javaClass.simpleName}"); false }
            AppLog.i(TAG, "Hängende Kopplung $address abgebrochen: $cancelled")
            runCatching { Thread.sleep(300) }
        }
        // removeBond ist im SDK versteckt, gibt es aber zur Laufzeit: Reflection mit Fallback.
        val ok = runCatching {
            val m = dev.javaClass.getMethod("removeBond")
            m.invoke(dev) as Boolean
        }.getOrElse { t1 ->
            runCatching {
                val m = dev.javaClass.getDeclaredMethod("removeBond")
                m.isAccessible = true
                m.invoke(dev) as Boolean
            }.getOrElse { t2 -> AppLog.e(TAG, "removeBond($address) nicht möglich", t2); false }
        }
        AppLog.i(TAG, "Alte Kopplung $address entfernt: $ok")
        return ok
    }

    /** Verdeckte Methode `createRfcommSocket(int)` – der feste Kanal 1 – per Reflection. */
    private fun reflected(dev: BluetoothDevice, channel: Int): BluetoothSocket? = runCatching {
        val m = dev.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
        m.invoke(dev, channel) as BluetoothSocket
    }.getOrElse { t ->
        runCatching {
            val m = dev.javaClass.getDeclaredMethod("createRfcommSocket", Int::class.javaPrimitiveType)
            m.isAccessible = true
            m.invoke(dev, channel) as BluetoothSocket
        }.getOrElse { AppLog.w(TAG, "Kanal-${channel}-Socket auf dieser ROM nicht verfügbar: ${t.javaClass.simpleName}"); null }
    }

    override fun connect(address: String, path: ConnectPath, timeoutMs: Long): ConnResult {
        val dev = remote(address) ?: return ConnResult(false, 0, "Gerät $address nicht abrufbar", gone = true)
        val wasBonded = bondState(address) == BondState.BONDED
        cancelDiscovery() // Pflicht: Suche beenden VOR jedem Verbindungsaufbau
        val t0 = SystemClock.elapsedRealtime()
        val s: BluetoothSocket? = when (path) {
            ConnectPath.SECURE -> runCatching { dev.createRfcommSocketToServiceRecord(SPP) }.getOrNull()
            ConnectPath.INSECURE -> runCatching { dev.createInsecureRfcommSocketToServiceRecord(SPP) }.getOrNull()
            ConnectPath.CHANNEL1 -> reflected(dev, 1)
        }
        if (s == null) {
            AppLog.w(TAG, "Verbindungsweg ${path.label} nicht verfügbar (ROM oder Permission)")
            return ConnResult(false, SystemClock.elapsedRealtime() - t0, "Dieser Socket-Weg ist auf dieser ROM nicht verfügbar", false)
        }
        var err: Throwable? = null
        val t = Thread { try { s.connect() } catch (e: Throwable) { err = e } }
        t.isDaemon = true; t.start(); t.join(timeoutMs)
        val ms = SystemClock.elapsedRealtime() - t0
        if (t.isAlive) {
            runCatching { s.close() } // der blockierte connect wird so beendet
            AppLog.w(TAG, "Verbindungszeit überschritten (${path.label}, ${timeoutMs} ms) – Socket geschlossen")
            return ConnResult(false, ms, "Zeitüberschreitung beim Verbindungsaufbau", false)
        }
        val e = err
        if (e != null) {
            val txt = fullException(e)
            AppLog.w(TAG, "Verbindungsfehler ${path.label} nach ${ms} ms: $txt")
            val gone = (wasBonded && bondState(address) == BondState.NONE) ||
                txt.contains("Host is down") || txt.contains("disconnected") || txt.contains("reset by peer")
            return ConnResult(false, ms, txt, gone)
        }
        liveSock = s // die Adapterprüfung nutzt die offene Verbindung, danach ist sie frei
        AppLog.i(TAG, "Verbunden über ${path.label} in ${ms} ms")
        return ConnResult(true, ms, null)
    }

    override fun verify(address: String): VerifyResult {
        val sock = liveSock ?: reflectedOpen(address) ?: return VerifyResult(false, null, 0)
        val t0 = SystemClock.elapsedRealtime()
        val text = runCatching {
            sock.outputStream.write("ATZ\r".toByteArray()); sock.outputStream.flush()
            ObdManager.readPrompt(sock.inputStream, 5_000)
        }.getOrElse { t -> AppLog.w(TAG, "Adapterprüfung $address: ${fullException(t)}"); null }
        runCatching { sock.close() }; liveSock = null // den Adapter für die Live-Session wieder frei machen
        val ms = SystemClock.elapsedRealtime() - t0
        AppLog.i(TAG, "Adapterprüfung $address: Antwort='${text ?: "(keine)"}' in ${ms} ms")
        return VerifyResult(text != null, text?.take(120), ms)
    }

    /** Falls die Verbindung aus `connect` nicht mehr da ist: gedachtnisgemäß Weg neu aufmachen. */
    private fun reflectedOpen(address: String): BluetoothSocket? {
        val dev = remote(address) ?: return null
        cancelDiscovery()
        val (_, memPath) = PairMemory.recall(settings, address)
        val order = buildList { if (memPath != null) add(memPath); ConnectPath.entries.forEach { if (it != memPath) add(it) } }
        for (path in order) {
            val s = when (path) {
                ConnectPath.SECURE -> runCatching { dev.createRfcommSocketToServiceRecord(SPP) }.getOrNull()
                ConnectPath.INSECURE -> runCatching { dev.createInsecureRfcommSocketToServiceRecord(SPP) }.getOrNull()
                ConnectPath.CHANNEL1 -> reflected(dev, 1)
            } ?: continue
            var err: Throwable? = null
            val t = Thread { try { s.connect() } catch (e: Throwable) { err = e } }
            t.isDaemon = true; t.start(); t.join(12_000)
            if (!t.isAlive && err == null) return s
            runCatching { s.close() }
            AppLog.w(TAG, "Prüf-Verbindung ${path.label} fehlgeschlagen: ${err?.let { fullException(it) } ?: "Zeitüberschreitung"}")
        }
        return null
    }

    override fun recall(address: String) = PairMemory.recall(settings, address)
    override fun remember(address: String, pin: String, path: ConnectPath) = PairMemory.remember(settings, address, pin, path.id)
}
