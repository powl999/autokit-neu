package app.neokit.glassdrive

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import app.neokit.core.AppLog

/**
 * The radio's Wi-Fi Direct group (group owner, address 192.168.49.1). Name and passphrase come from
 * the pairing code, so the phone can join without any dialog. Needs Android 10 (fixed group
 * credentials); older radios use WLAN or USB instead.
 */
class P2pGroup(private val ctx: Context, private val onChange: (String) -> Unit) {
    private val mgr: WifiP2pManager? = ctx.getSystemService(WifiP2pManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var channel: WifiP2pManager.Channel? = null
    private var wanted: Pair<String, Int>? = null
    @Volatile var state = "aus"; private set
    @Volatile var group: WifiP2pGroup? = null; private set
    @Volatile var clients = 0; private set
    private var retries = 0
    private var creating = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    val g = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(WifiP2pManager.EXTRA_WIFI_P2P_GROUP, WifiP2pGroup::class.java)
                    else @Suppress("DEPRECATION") i.getParcelableExtra(WifiP2pManager.EXTRA_WIFI_P2P_GROUP)
                    group = g
                    clients = g?.clientList?.size ?: 0
                    if (g != null && g.isGroupOwner) set("bereit (${g.frequency} MHz, ${clients} Handy)")
                    else if (wanted != null) set("Gruppe weg")
                }
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    val on = i.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, 0) == WifiP2pManager.WIFI_P2P_STATE_ENABLED
                    AppLog.i("gd", "wifi p2p enabled=$on")
                    if (on && wanted != null && group == null && !creating) main.postDelayed({ if (group == null && !creating) create() }, 500)
                }
            }
        }
    }

    val supported get() = mgr != null && Build.VERSION.SDK_INT >= 29

    /** band: 0 = auto, 1 = 2.4 GHz, 2 = 5 GHz, >= 2400 = fixed frequency in MHz. */
    @SuppressLint("MissingPermission")
    fun start(code: String, band: Int) {
        if (!supported) { set("nicht möglich (Android ${Build.VERSION.RELEASE})"); return }
        wanted = code to band
        if (channel == null) {
            val f = IntentFilter().apply {
                addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            }
            if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED) else ctx.registerReceiver(receiver, f)
            channel = mgr!!.initialize(ctx, Looper.getMainLooper()) { set("Kanal verloren"); channel = null }
        }
        // a stale group (other name, other app) would block ours: remove first, then create
        mgr!!.removeGroup(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() { main.postDelayed({ create() }, 300) }
            override fun onFailure(reason: Int) { create() }
        })
    }

    @SuppressLint("MissingPermission")
    private fun create() {
        val (code, band) = wanted ?: return
        val ch = channel ?: return
        val b = WifiP2pConfig.Builder()
            .setNetworkName(PairCode.networkName(code))
            .setPassphrase(PairCode.passphrase(code))
            .enablePersistentMode(false)
        // band 0/1/2 = auto/2.4/5 GHz; a value >= 2400 is a fixed channel frequency in MHz (tests:
        // put the group on the phone's Wi-Fi channel so the phone does not have to hop channels)
        if (band >= 2400) b.setGroupOperatingFrequency(band)
        else b.setGroupOperatingBand(when (band) { 1 -> WifiP2pConfig.GROUP_OWNER_BAND_2GHZ; 2 -> WifiP2pConfig.GROUP_OWNER_BAND_5GHZ; else -> WifiP2pConfig.GROUP_OWNER_BAND_AUTO })
        val cfg = b.build()
        set("startet …")
        creating = true
        try {
            mgr!!.createGroup(ch, cfg, object : WifiP2pManager.ActionListener {
                override fun onSuccess() { creating = false; retries = 0; AppLog.i("gd", "p2p group ${cfg.networkName} created"); requestInfo() }
                override fun onFailure(reason: Int) {
                    creating = false
                    // BUSY while our own group already stands is fine
                    if (reason == WifiP2pManager.BUSY && group?.isGroupOwner == true) { requestInfo(); return }
                    set("Fehler ${reason(reason)}")
                    AppLog.w("gd", "p2p createGroup failed: ${reason(reason)}")
                    if (wanted != null && retries++ < 5) main.postDelayed({ create() }, 2_000L * retries)
                }
            })
        } catch (e: SecurityException) {
            creating = false
            set("Berechtigung fehlt (Geräte in der Nähe)")
            AppLog.w("gd", "p2p permission", e)
        }
    }

    @SuppressLint("MissingPermission")
    private fun requestInfo() {
        val ch = channel ?: return
        runCatching {
            mgr!!.requestGroupInfo(ch) { g -> group = g; if (g != null) set("bereit (${g.frequency} MHz)") }
        }
    }

    fun stop() {
        wanted = null
        val ch = channel
        if (ch != null) mgr?.removeGroup(ch, null)
        runCatching { ctx.unregisterReceiver(receiver) }
        channel = null
        group = null
        set("aus")
    }

    private fun set(s: String) { state = s; main.post { onChange(s) } }

    private fun reason(r: Int) = when (r) {
        WifiP2pManager.P2P_UNSUPPORTED -> "nicht unterstützt"
        WifiP2pManager.BUSY -> "beschäftigt"
        WifiP2pManager.ERROR -> "intern"
        else -> "$r"
    }
}
