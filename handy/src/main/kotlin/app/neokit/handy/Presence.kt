package app.neokit.handy

import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothDevice
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.companion.CompanionDeviceService
import android.companion.DevicePresenceEvent
import android.companion.ObservingDevicePresenceRequest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.os.Build

/**
 * Auto start. Android 12+: the radio is registered as companion device; the system wakes
 * [PresenceService] when it comes into Bluetooth range, which may start the foreground service from
 * the background. Older Android or without association: boot and Bluetooth-connection broadcasts.
 */
object Presence {
    /** true only after the system said "away"; unknown counts as present. */
    @Volatile var radioAway = false
    @Volatile var lastEvent = "—"

    fun cdmAvailable(ctx: Context) = ctx.packageManager.hasSystemFeature("android.software.companion_device_setup")

    @SuppressLint("MissingPermission")
    fun associate(act: Activity, address: String, requestCode: Int) {
        val cdm = act.getSystemService(CompanionDeviceManager::class.java) ?: return
        val req = AssociationRequest.Builder()
            .addDeviceFilter(BluetoothDeviceFilter.Builder().setAddress(address).build())
            .setSingleDevice(true).build()
        val cb = object : CompanionDeviceManager.Callback() {
            @Deprecated("API < 33") override fun onDeviceFound(sender: IntentSender) { start(sender) }
            override fun onAssociationPending(sender: IntentSender) { start(sender) }
            override fun onAssociationCreated(info: AssociationInfo) { created(act, info.id) }
            override fun onFailure(error: CharSequence?) { BLog.i("Begleitgerät: Fehler ${error ?: ""}") }
            fun start(s: IntentSender) = runCatching { act.startIntentSenderForResult(s, requestCode, null, 0, 0, 0) }
        }
        if (Build.VERSION.SDK_INT >= 33) cdm.associate(req, act.mainExecutor, cb) else @Suppress("DEPRECATION") cdm.associate(req, cb, null)
    }

    /** After the system dialog (API 33+ delivers the id in the callback; older ones via the result). */
    fun created(ctx: Context, id: Int) {
        val prefs = Prefs(ctx)
        prefs.associationId = id
        BLog.i("Begleitgerät registriert (id $id)")
        observe(ctx)
    }

    /** Ask the system to watch the radio's presence (API 31+). */
    @SuppressLint("MissingPermission")
    fun observe(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return false
        val cdm = ctx.getSystemService(CompanionDeviceManager::class.java) ?: return false
        val prefs = Prefs(ctx)
        return runCatching {
            if (Build.VERSION.SDK_INT >= 36 && prefs.associationId >= 0)
                cdm.startObservingDevicePresence(ObservingDevicePresenceRequest.Builder().setAssociationId(prefs.associationId).build())
            else @Suppress("DEPRECATION") cdm.startObservingDevicePresence(prefs.radioAddress)
            BLog.i("Anwesenheit des Radios wird beobachtet")
            true
        }.getOrElse { BLog.i("Beobachten nicht möglich: ${it.javaClass.simpleName} ${it.message ?: ""}"); false }
    }

    fun associated(ctx: Context): Boolean {
        val cdm = ctx.getSystemService(CompanionDeviceManager::class.java) ?: return false
        val addr = Prefs(ctx).radioAddress
        return runCatching {
            if (Build.VERSION.SDK_INT >= 33) cdm.myAssociations.any { it.deviceMacAddress?.toString().equals(addr, true) }
            else @Suppress("DEPRECATION") cdm.associations.any { it.equals(addr, true) }
        }.getOrDefault(false)
    }

    internal fun appeared(ctx: Context) {
        radioAway = false; lastEvent = "Radio in Reichweite"
        BLog.i("System: Radio in Reichweite")
        BridgeService.start(ctx, "Radio erschienen")
        BridgeService.instance?.client?.wake()
    }

    internal fun gone() { radioAway = true; lastEvent = "Radio außer Reichweite"; BLog.i("System: Radio außer Reichweite") }
}

/** Woken by the system (companion device presence, Android 12+). */
class PresenceService : CompanionDeviceService() {
    @Deprecated("API 31-32") override fun onDeviceAppeared(address: String) { Presence.appeared(this) }
    @Deprecated("API 31-32") override fun onDeviceDisappeared(address: String) { Presence.gone() }
    @Deprecated("API 33-35") override fun onDeviceAppeared(info: AssociationInfo) { Presence.appeared(this) }
    @Deprecated("API 33-35") override fun onDeviceDisappeared(info: AssociationInfo) { Presence.gone() }
    override fun onDevicePresenceEvent(event: DevicePresenceEvent) {
        when (event.event) {
            DevicePresenceEvent.EVENT_BT_CONNECTED, DevicePresenceEvent.EVENT_BLE_APPEARED -> Presence.appeared(this)
            DevicePresenceEvent.EVENT_BT_DISCONNECTED, DevicePresenceEvent.EVENT_BLE_DISAPPEARED -> Presence.gone()
        }
    }
}

/** Fallback auto start: after boot and when any Bluetooth link to the chosen radio comes up. */
class StartReceiver : BroadcastReceiver() {
    @SuppressLint("MissingPermission")
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> BridgeService.start(ctx, intent.action!!.substringAfterLast('.'))
            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                @Suppress("DEPRECATION") val d = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                if (d != null && d.address.equals(Prefs(ctx).radioAddress, true)) Presence.appeared(ctx)
            }
        }
    }
}

