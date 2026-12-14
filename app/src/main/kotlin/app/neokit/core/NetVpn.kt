package app.neokit.core

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import app.neokit.net.TunStack
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Internet for the whole radio through the phone bridge: a local VPN whose packets are handled by
 * [TunStack] and carried over Bluetooth; the phone makes the real connections. Runs only while
 * the bridge is READY and the phone agreed to share.
 */
class NetVpn : VpnService() {
    companion object {
        @Volatile var running = false; private set
        @Volatile var stack: TunStack? = null; private set
        @Volatile var info = "aus"; private set
        private const val STOP = "app.neokit.vpn.STOP"

        /** null = permission given; else an Intent the user must confirm once. */
        fun consent(ctx: Context): Intent? = VpnService.prepare(ctx)

        fun start(ctx: Context) {
            if (consent(ctx) != null) { info = "Freigabe fehlt (Einstellungen › Handy-Brücke)"; return }
            runCatching { ctx.startService(Intent(ctx, NetVpn::class.java)) }.onFailure { info = "Start fehlgeschlagen: ${it.javaClass.simpleName}" }
        }

        fun stop(ctx: Context) { if (running) runCatching { ctx.startService(Intent(ctx, NetVpn::class.java).setAction(STOP)) } }
    }

    private var tun: ParcelFileDescriptor? = null
    @Volatile private var alive = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { shutdown("aus"); stopSelf(); return START_NOT_STICKY }
        if (running) return START_NOT_STICKY
        val b = Builder().setSession("NeoKit – Internet vom Handy")
            .addAddress("10.111.0.2", 24).addRoute("0.0.0.0", 0).addDnsServer("10.111.0.1")
            .setMtu(1500).setBlocking(true)
        if (Build.VERSION.SDK_INT >= 29) b.setMetered(true)          // phone data: apps should be careful
        val fd = runCatching { b.establish() }.getOrNull()
        if (fd == null) { info = "VPN nicht möglich (Freigabe?)"; stopSelf(); return START_NOT_STICKY }
        tun = fd; alive = true; running = true
        val out = FileOutputStream(fd.fileDescriptor)
        val st = TunStack({ p -> synchronized(out) { runCatching { out.write(p) } } }, { f -> BridgeService.sendBin(f) })
        stack = st
        BridgeService.netHandler = { f -> st.fromPhone(f) }
        Thread({
            val inp = FileInputStream(fd.fileDescriptor)
            val buf = ByteArray(32 * 1024)
            try { while (alive) { val n = inp.read(buf); if (n > 0) st.fromTun(buf, n) } } catch (_: Exception) {}
        }, "neokit-vpn-read").start()
        Thread({
            try { while (alive) { Thread.sleep(1000); st.tick() } } catch (_: InterruptedException) {}
        }, "neokit-vpn-tick").apply { isDaemon = true }.start()
        info = "an – Internet über das Handy"
        AppLog.i("bridge", "VPN an")
        return START_NOT_STICKY
    }

    private fun shutdown(why: String) {
        if (!running) return
        alive = false; running = false
        BridgeService.netHandler = null
        stack?.reset(); stack = null
        runCatching { tun?.close() }; tun = null
        info = why
        AppLog.i("bridge", "VPN aus: $why")
    }

    override fun onRevoke() { shutdown("vom System beendet"); stopSelf() }
    override fun onDestroy() { shutdown("aus"); super.onDestroy() }
}
