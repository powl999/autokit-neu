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
import android.provider.Settings as SysSettings
import android.widget.ArrayAdapter
import app.neokit.core.AppLog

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
            pick(act, ad, it, onPicked)
        }
        dlg.show()
    }

    @SuppressLint("MissingPermission")
    private fun pick(act: Activity, ad: BluetoothAdapter, it: Item, onPicked: (String) -> Unit) {
        onPicked(it.address)
        if (it.paired) return
        runCatching {
            val d = ad.getRemoteDevice(it.address)
            if (d.bondState == BluetoothDevice.BOND_NONE) {
                AppLog.i("obd", "Kopple Adapter")
                d.createBond()
            }
        }.onFailure { e -> AppLog.i("obd", "Koppeln fehlgeschlagen: ${e.javaClass.simpleName}") }
    }

    private fun info(act: Activity, title: String, msg: String) {
        runCatching { AlertDialog.Builder(act).setTitle(title).setMessage(msg).setPositiveButton("OK", null).show() }
    }
}
