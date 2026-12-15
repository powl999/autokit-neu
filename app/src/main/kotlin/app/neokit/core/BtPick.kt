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
        try {
            if (!available(act)) { legacyPicker(act, done); return }
            val cdm = act.getSystemService(CompanionDeviceManager::class.java) ?: run { legacyPicker(act, done); return }
            val req = AssociationRequest.Builder().addDeviceFilter(BluetoothDeviceFilter.Builder().build()).setSingleDevice(false).build()
            val go: (IntentSender) -> Unit = { snd ->
                runCatching { act.startIntentSenderForResult(snd, requestCode, null, 0, 0, 0) }.onFailure { legacyPicker(act, done) }
            }
            val fail: (CharSequence?) -> Unit = { e -> AppLog.i("obd", "Geräteauswahl: ${e ?: "Fehler"}"); legacyPicker(act, done) }
            if (Build.VERSION.SDK_INT >= 33) Cdm33.associate(act, cdm, req, go, fail) else CdmOld.associate(cdm, req, go, fail)
        } catch (t: Throwable) {
            AppLog.i("obd", "Geräteauswahl nicht möglich: ${t.javaClass.simpleName}")
            legacyPicker(act, done)
        }
    }

    /** Android 8–12: only the old callback methods (no classes from newer Android in this class). */
    private object CdmOld {
        fun associate(cdm: CompanionDeviceManager, req: AssociationRequest, go: (IntentSender) -> Unit, fail: (CharSequence?) -> Unit) {
            @Suppress("DEPRECATION")
            cdm.associate(req, object : CompanionDeviceManager.Callback() {
                @Deprecated("API < 33") override fun onDeviceFound(sender: IntentSender) = go(sender)
                override fun onFailure(error: CharSequence?) = fail(error)
            }, null)
        }
    }

    @android.annotation.TargetApi(33)
    private object Cdm33 {
        @SuppressLint("MissingPermission")
        fun device(ctx: Context, data: Intent): BluetoothDevice? {
            @Suppress("DEPRECATION") val info = data.getParcelableExtra<AssociationInfo>(CompanionDeviceManager.EXTRA_ASSOCIATION)
            return info?.deviceMacAddress?.toString()?.uppercase()?.let { ctx.getSystemService(BluetoothManager::class.java)?.adapter?.getRemoteDevice(it) }
        }

        fun associate(act: Activity, cdm: CompanionDeviceManager, req: AssociationRequest, go: (IntentSender) -> Unit, fail: (CharSequence?) -> Unit) {
            cdm.associate(req, act.mainExecutor, object : CompanionDeviceManager.Callback() {
                override fun onAssociationPending(sender: IntentSender) = go(sender)
                override fun onAssociationCreated(info: AssociationInfo) {}
                override fun onFailure(error: CharSequence?) = fail(error)
            })
        }
    }

    /** Device address from the chooser's result, paired if needed. */
    @SuppressLint("MissingPermission")
    fun result(ctx: Context, data: Intent?): String? {
        data ?: return null
        return try {
            val dev: BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33) Cdm33.device(ctx, data)
                else @Suppress("DEPRECATION") data.getParcelableExtra(CompanionDeviceManager.EXTRA_DEVICE)
            dev?.let { bond(it); it.address }
        } catch (t: Throwable) { AppLog.i("obd", "Auswahl unlesbar: ${t.javaClass.simpleName}"); null }
    }

    @SuppressLint("MissingPermission")
    private fun bond(d: BluetoothDevice) {
        runCatching { if (d.bondState == BluetoothDevice.BOND_NONE) { AppLog.i("obd", "Kopple ${d.address}"); d.createBond() } }
            .onFailure { AppLog.i("obd", "Koppeln fehlgeschlagen: ${it.javaClass.simpleName}") }
    }

    /** Classic AOSP device picker (also scans); answers by broadcast. */
    @SuppressLint("MissingPermission")
    private fun legacyPicker(act: Activity, done: (String?) -> Unit) = try { legacy(act, done) } catch (t: Throwable) {
        AppLog.i("obd", "Gerätepicker nicht möglich: ${t.javaClass.simpleName}"); done(null)
    }

    @SuppressLint("MissingPermission")
    private fun legacy(act: Activity, done: (String?) -> Unit) {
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
