package app.neokit.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings as SysSettings
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.Toast
import app.neokit.core.AndroidBtPair
import app.neokit.core.AppLog
import app.neokit.core.PairRegistry
import app.neokit.core.PairStatus
import app.neokit.core.Settings
import app.neokit.obd.ObdPairFlow
import app.neokit.obd.PairFailReason
import app.neokit.obd.PairOutcome
import app.neokit.obd.PairState

/**
 * Own Bluetooth search for the OBD adapter, like OBD apps do: lists paired and found devices
 * (OBD-like names first), pairs the chosen one (system PIN dialog). Works without the radio's
 * Bluetooth settings. Android < 12 needs the location permission and location switched on.
 */
object BtScanDialog {
    const val REQ = 43
    private val OBD_NAME = Regex("obd|elm|v-?link|vgate|icar|konnwei|veepeak|obdlink|carista|scan", RegexOption.IGNORE_CASE)

    fun permissions(): Array<String> = if (Build.VERSION.SDK_INT >= 31)
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    fun missing(act: Activity) = permissions().filter { act.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

    /** Entry point: asks for permissions first (then call again from onRequestPermissionsResult). */
    fun open(act: Activity, onPicked: (String) -> Unit) {
        try {
            val m = missing(act)
            if (m.isNotEmpty()) { act.requestPermissions(m.toTypedArray(), REQ); return }
            val ad = act.getSystemService(BluetoothManager::class.java)?.adapter
            if (ad == null) { info(act, act.tr("Kein Bluetooth", "No Bluetooth"), act.tr("Android meldet keinen Bluetooth-Adapter.", "Android reports no Bluetooth adapter.")); return }
            @SuppressLint("MissingPermission")
            if (!ad.isEnabled) { runCatching { act.startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }; return }
            if (Build.VERSION.SDK_INT < 31 && !locationOn(act)) {
                AlertDialog.Builder(act).setTitle(act.tr("Standort einschalten", "Turn on location"))
                    .setMessage(act.tr("Android 9–11 findet Bluetooth-Geräte nur bei eingeschaltetem Standort. NeoKit nutzt den Standort dafür nicht.",
                        "Android 9–11 only finds Bluetooth devices with location on."))
                    .setPositiveButton(act.tr("Einstellungen", "Settings")) { _, _ -> runCatching { act.startActivity(Intent(SysSettings.ACTION_LOCATION_SOURCE_SETTINGS)) } }
                    .setNegativeButton(act.tr("Nur gekoppelte", "Paired only")) { _, _ -> show(act, ad, onPicked, scan = false) }
                    .show()
                return
            }
            show(act, ad, onPicked, scan = true)
        } catch (t: Throwable) {
            AppLog.i("obd", "Suche nicht möglich: ${t.javaClass.simpleName} ${t.message ?: ""}")
            info(act, act.tr("Suche nicht möglich", "Search not possible"), "${t.javaClass.simpleName}: ${t.message ?: ""}")
        }
    }

    private fun locationOn(c: Context): Boolean = runCatching {
        val lm = c.getSystemService(LocationManager::class.java)
        if (Build.VERSION.SDK_INT >= 28) lm.isLocationEnabled else lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) || lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
    }.getOrDefault(true)

    private class Item(val address: String, var name: String, val paired: Boolean) {
        val obd get() = OBD_NAME.containsMatchIn(name)
        override fun toString() = (if (obd) "★ " else "") + name.ifEmpty { "(ohne Namen)" } + "\n" + address + if (paired) " · gekoppelt" else ""
    }

    @SuppressLint("MissingPermission")
    private fun show(act: Activity, ad: BluetoothAdapter, onPicked: (String) -> Unit, scan: Boolean) {
        val items = ArrayList<Item>()
        runCatching { ad.bondedDevices.forEach { items += Item(it.address, it.name ?: "", true) } }
        val list = ArrayAdapter<Item>(act, android.R.layout.simple_list_item_1, ArrayList())
        fun refresh() {
            list.clear()
            list.addAll(items.sortedWith(compareByDescending<Item> { it.obd }.thenByDescending { it.paired }.thenBy { it.name.lowercase() }))
        }
        refresh()
        val dlg = AlertDialog.Builder(act)
            .setTitle(act.tr(if (scan) "OBD-Adapter suchen …" else "Gekoppelte Geräte", if (scan) "Searching OBD adapter …" else "Paired devices"))
            .setAdapter(list, null)
            .setNegativeButton(act.tr("Abbrechen", "Cancel"), null)
            .create()
        val rx = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                when (i.action) {
                    BluetoothDevice.ACTION_FOUND -> {
                        @Suppress("DEPRECATION") val d = i.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
                        val name = runCatching { d.name }.getOrNull() ?: i.getStringExtra(BluetoothDevice.EXTRA_NAME) ?: ""
                        // Für den Automaten und den Log: Name, Adresse, Klasse, Bond-Zustand.
                        val cls = runCatching { d.bluetoothClass?.majorDeviceClass }.getOrNull()
                        val bond = runCatching { d.bondState }.getOrNull()
                        PairRegistry.note(d.address, name, cls)
                        AppLog.i("obdpair", "Gefunden: '$name' ${d.address} Klasse=$cls Bond=" + when (bond) {
                            0 -> "nicht gekoppelt"; 1 -> "koppelt"; 2 -> "gekoppelt"; else -> "?"
                        })
                        val old = items.firstOrNull { it.address == d.address }
                        if (old == null) items += Item(d.address, name, false) else if (old.name.isEmpty()) old.name = name
                        refresh()
                    }
                    BluetoothAdapter.ACTION_DISCOVERY_FINISHED ->
                        dlg.setTitle(act.tr("Suche fertig – Adapter antippen", "Search done – tap the adapter"))
                }
            }
        }
        if (scan) {
            val f = IntentFilter(BluetoothDevice.ACTION_FOUND).apply { addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED) }
            act.registerReceiver(rx, f)
            runCatching { ad.cancelDiscovery(); ad.startDiscovery() }.onFailure { AppLog.i("obd", "Suche: ${it.javaClass.simpleName}") }
        }
        dlg.setOnDismissListener {
            if (scan) { runCatching { ad.cancelDiscovery() }; runCatching { act.unregisterReceiver(rx) } }
        }
        dlg.listView.setOnItemClickListener { _, _, pos, _ ->
            val it = list.getItem(pos) ?: return@setOnItemClickListener
            dlg.dismiss()
            pick(act, it, onPicked)
        }
        dlg.show()
    }

    private val busy = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Der Kopplungs-Automat läuft im Hintergrund; das Ergebnis kommt als deutsche Meldung. */
    private fun pick(act: Activity, it: Item, onPicked: (String) -> Unit) {
        val settings = Settings(act.applicationContext)
        AndroidBtPair.init(act.applicationContext, settings)
        val flow = ObdPairFlow(AndroidBtPair, log = { AppLog.i("obdpair", it) }, onState = { PairStatus.setState(it) })
        // Nur eine Kopplung zur Zeit: zwei Automaten auf demselben Adapter stören sich gegenseitig
        // (Pauls Radio 17.12.: "Versuch 3/3" lief zweimal parallel, der Bond blieb hängen).
        if (!busy.compareAndSet(false, true)) {
            AppLog.i("obdpair", "Kopplung läuft schon – zweiter Start ignoriert")
            Toast.makeText(act, act.tr("Kopplung läuft schon …", "Pairing already running …"), Toast.LENGTH_SHORT).show()
            return
        }
        AppLog.i("obdpair", "Kopplung gestartet für ${it.address} (${it.name.ifEmpty { "(ohne Namen)" }})")
        Thread {
            val outcome = try { flow.run(it.address, it.name.ifEmpty { "?" }) } finally { busy.set(false) }
            Handler(Looper.getMainLooper()).post { deliver(act, outcome, it.address, it.name, onPicked) }
        }.start()
    }

    /** Erfolg → Adresse merken und die Lesung starten; Fehler → Cause + nächste Handlung. */
    private fun deliver(act: Activity, o: PairOutcome, address: String, name: String, onPicked: (String) -> Unit) {
        PairStatus.update(o)
        // Die Seite kann inzwischen zu sein (Kopplung dauert bis ~1 min): dann kein Dialog, sonst
        // BadTokenException (Absturz auf Pauls Radio, 16.12. 18:35). Erfolg trotzdem übernehmen.
        if (act.isFinishing || act.isDestroyed) {
            if (o is PairOutcome.Success) onPicked(o.address)
            else if (o is PairOutcome.Failure && (o.state == PairState.CONNECT || o.state == PairState.VERIFY)) onPicked(address)
            return
        }
        when (o) {
            is PairOutcome.Success -> {
                onPicked(o.address)
                val wie = if (o.pin == ObdPairFlow.NO_PIN) "verbunden" else "gekoppelt und verbunden"
                Toast.makeText(act, "Adapter $wie – NeoKit startet die OBD2-Lesung.", Toast.LENGTH_LONG).show()
            }
            is PairOutcome.Failure -> {
                val msg = buildString {
                    append(o.reason.de)
                    append("\nNächster Schritt: ").append(o.reason.nextAction)
                    if (o.detail.isNotBlank()) append("\nDetails: ").append(o.detail)
                    if (o.triedPins.isNotEmpty()) append("\nGetestet: PIN ${o.triedPins.joinToString(", ")}")
                    if (o.triedPaths.isNotEmpty()) append("\nGetestet: ").append(o.triedPaths.joinToString { p -> p.label })
                }
                // Gekoppelt, aber (noch) stumm: Adresse trotzdem merken, die Session darf wiederholen.
                if (o.state == PairState.CONNECT || o.state == PairState.VERIFY) onPicked(address)
                if (o.reason == PairFailReason.PIN_ALL_WRONG) {
                    AlertDialog.Builder(act)
                        .setTitle(act.tr("Alle PINs abgelehnt", "All PINs declined"))
                        .setMessage(msg)
                        .setPositiveButton(act.tr("Eigene PIN eingeben", "Enter own PIN")) { _, _ -> ownPin(act, address, name, onPicked) }
                        .setNegativeButton(act.tr("Später", "Later"), null)
                        .show()
                } else info(act, act.tr("Kopplung fehlgeschlagen", "Pairing failed"), msg)
            }
        }
    }

    /** Eigene PIN (steht auf manchen Adaptern auf dem Etikett): steht vorn in der Liste. */
    private fun ownPin(act: Activity, address: String, name: String, onPicked: (String) -> Unit) {
        val input = EditText(act).apply {
            hint = "z. B. 1234"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        AlertDialog.Builder(act)
            .setTitle(act.tr("Eigene PIN", "Own PIN"))
            .setMessage(act.tr("Die üblichen PINs (1234, 0000, 6789) wurden abgelehnt. Manche Adapter haben eine andere – siehe Etikett oder Handbuch des Adapters.",
                "The usual PINs were declined. Some adapters use another one – see the adapter's label or manual."))
            .setView(input)
            .setPositiveButton(act.tr("Mit dieser PIN koppeln", "Pair with this PIN")) { _, _ ->
                val pin = input.text.toString().trim()
                if (pin.isEmpty()) return@setPositiveButton
                val settings = Settings(act.applicationContext)
                AndroidBtPair.init(act.applicationContext, settings)
                val flow = ObdPairFlow(AndroidBtPair, log = { AppLog.i("obdpair", it) }, onState = { PairStatus.setState(it) })
                if (!busy.compareAndSet(false, true)) { AppLog.i("obdpair", "Kopplung läuft schon – zweiter Start ignoriert"); return@setPositiveButton }
                AppLog.i("obdpair", "Kopplung mit eigener PIN gestartet für $address")
                Thread {
                    val outcome = try { flow.runWithPin(address, pin, name) } finally { busy.set(false) }
                    Handler(Looper.getMainLooper()).post { deliver(act, outcome, address, name, onPicked) }
                }.start()
            }
            .setNegativeButton(act.tr("Abbrechen", "Cancel"), null)
            .show()
    }

    private fun info(act: Activity, title: String, msg: String) {
        runCatching { AlertDialog.Builder(act).setTitle(title).setMessage(msg).setPositiveButton("OK", null).show() }
    }
}