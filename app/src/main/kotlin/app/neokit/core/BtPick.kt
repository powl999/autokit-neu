package app.neokit.core

import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.IntentSender
import android.os.Build

/**
 * Pick and pair a Bluetooth device (OBD adapter) without the radio's Bluetooth settings, which on
 * head units often only handle phones. Uses the system "choose device" dialog (companion device
 * manager); old/odd systems without it get the classic device picker. Pairing via createBond().
 */
object BtPick {
    fun available(ctx: Context) = ctx.packageManager.hasSystemFeature("android.software.companion_device_setup")

    /** Opens the system device chooser; result arrives in onActivityResult(requestCode) → [result]. */
    fun start(act: Activity, requestCode: Int, done: (String?) -> Unit) {
        if (!available(act)) { legacyPicker(act, done); return }
        val cdm = act.getSystemService(CompanionDeviceManager::class.java) ?: run { legacyPicker(act, done); return }
        val req = AssociationRequest.Builder().addDeviceFilter(BluetoothDeviceFilter.Builder().build()).setSingleDevice(false).build()
        val cb = object : CompanionDeviceManager.Callback() {
            @Deprecated("API < 33") override fun onDeviceFound(sender: IntentSender) { go(sender) }
            override fun onAssociationPending(sender: IntentSender) { go(sender) }
            override fun onAssociationCreated(info: AssociationInfo) {}
            override fun onFailure(error: CharSequence?) { AppLog.i("obd", "Geräteauswahl: ${error ?: "Fehler"}"); legacyPicker(act, done) }
            fun go(s: IntentSender) = runCatching { act.startIntentSenderForResult(s, requestCode, null, 0, 0, 0) }.onFailure { legacyPicker(act, done) }
        }
        if (Build.VERSION.SDK_INT >= 33) cdm.associate(req, act.mainExecutor, cb) else @Suppress("DEPRECATION") cdm.associate(req, cb, null)
    }

    /** Device address from the chooser's result, paired if needed. */
    @SuppressLint("MissingPermission")
    fun result(ctx: Context, data: Intent?): String? {
        data ?: return null
        val dev: BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33) {
            @Suppress("DEPRECATION") val info = data.getParcelableExtra<AssociationInfo>(CompanionDeviceManager.EXTRA_ASSOCIATION)
            info?.deviceMacAddress?.toString()?.uppercase()?.let { adapter(ctx)?.getRemoteDevice(it) }
        } else @Suppress("DEPRECATION") data.getParcelableExtra(CompanionDeviceManager.EXTRA_DEVICE)
        dev ?: return null
        bond(dev)
        return dev.address
    }

    @SuppressLint("MissingPermission")
    private fun bond(d: BluetoothDevice) {
        runCatching { if (d.bondState == BluetoothDevice.BOND_NONE) { AppLog.i("obd", "Kopple ${d.address}"); d.createBond() } }
            .onFailure { AppLog.i("obd", "Koppeln fehlgeschlagen: ${it.javaClass.simpleName}") }
    }

    private fun adapter(ctx: Context) = ctx.getSystemService(BluetoothManager::class.java)?.adapter

    /** Classic AOSP device picker (also scans); answers by broadcast. */
    @SuppressLint("MissingPermission")
    private fun legacyPicker(act: Activity, done: (String?) -> Unit) {
        val rx = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                runCatching { act.unregisterReceiver(this) }
                @Suppress("DEPRECATION") val d = i.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                d?.let { bond(it) }
                done(d?.address)
            }
        }
        val f = IntentFilter("android.bluetooth.devicepicker.action.DEVICE_SELECTED")
        if (Build.VERSION.SDK_INT >= 33) act.registerReceiver(rx, f, Context.RECEIVER_EXPORTED) else act.registerReceiver(rx, f)
        val i = Intent("android.bluetooth.devicepicker.action.LAUNCH")
            .putExtra("android.bluetooth.devicepicker.extra.NEED_AUTH", false)
            .putExtra("android.bluetooth.devicepicker.extra.FILTER_TYPE", 0)
            .putExtra("android.bluetooth.devicepicker.extra.LAUNCH_PACKAGE", act.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        runCatching { act.startActivity(i) }.onFailure { runCatching { act.unregisterReceiver(rx) }; done(null) }
    }
}
