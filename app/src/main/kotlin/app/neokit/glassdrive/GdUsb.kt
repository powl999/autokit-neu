package app.neokit.glassdrive

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbManager
import app.neokit.core.AppLog
import app.neokit.protocol.Wire
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.concurrent.thread

/**
 * GlassDrive over USB cable (Android Open Accessory, radio = USB host).
 *
 * A phone on the radio's USB port is switched into accessory mode with GlassDrive's own
 * identification (manufacturer "NeoKit", model "GlassDrive Radio"). Android Auto on the phone only
 * answers to manufacturer "Android" / model "Android Auto", so it stays out; on the phone the
 * GlassDrive app is opened by its accessory filter. After the switch the phone comes back as
 * 18D1:2D00 (or 2D01 with adb) with one bulk IN and one bulk OUT endpoint: that is the stream.
 *
 * Only when the car page is in GlassDrive mode, and never for the Carlinkit dongle or devices that
 * do not look like a phone (no vendor-specific or MTP/PTP interface).
 */
class GdUsb(private val ctx: Context, private val onConn: (GdConn) -> Unit) {
    private val usb = ctx.getSystemService(UsbManager::class.java)
    private val action = "app.neokit.GD_USB_PERMISSION"
    private var registered = false
    @Volatile private var active: UsbConn? = null
    private val switched = HashSet<String>()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED, action -> scan()
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val d = dev(i) ?: return
                    if (active?.device?.deviceName == d.deviceName) { AppLog.i("gd", "usb: phone unplugged"); active?.close(); active = null }
                    switched.remove(d.deviceName)
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun dev(i: Intent): UsbDevice? = i.getParcelableExtra(UsbManager.EXTRA_DEVICE)

    fun start() {
        if (registered || usb == null) return
        val f = IntentFilter().apply { addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED); addAction(UsbManager.ACTION_USB_DEVICE_DETACHED); addAction(action) }
        ctx.registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED)
        registered = true
        scan()
    }

    fun stop() {
        if (registered) runCatching { ctx.unregisterReceiver(receiver) }
        registered = false
        active?.close(); active = null
    }

    /** Looks for a phone in accessory mode (then streams) or a phone to switch. */
    @Synchronized fun scan() {
        val um = usb ?: return
        if (active != null) return
        for (d in um.deviceList.values) {
            if (d.vendorId == Wire.USB_VENDOR) continue                     // the Android Auto dongle
            if (isAccessory(d)) { open(d); return }
            if (looksLikePhone(d) && d.deviceName !in switched) { switchToAccessory(d); return }
        }
    }

    private fun isAccessory(d: UsbDevice) = d.vendorId == GOOGLE && d.productId in ACCESSORY_PIDS

    private fun looksLikePhone(d: UsbDevice): Boolean {
        for (i in 0 until d.interfaceCount) {
            val c = d.getInterface(i).interfaceClass
            if (c == UsbConstants.USB_CLASS_VENDOR_SPEC || c == UsbConstants.USB_CLASS_STILL_IMAGE) return true
        }
        return false
    }

    private fun permitted(d: UsbDevice): Boolean {
        val um = usb ?: return false
        if (um.hasPermission(d)) return true
        val pi = PendingIntent.getBroadcast(ctx, 0, Intent(action).setPackage(ctx.packageName), PendingIntent.FLAG_MUTABLE)
        um.requestPermission(d, pi)
        AppLog.i("gd", "usb: asking for permission for ${d.productName ?: d.deviceName}")
        return false
    }

    private fun switchToAccessory(d: UsbDevice) {
        if (!permitted(d)) return
        val c = usb?.openDevice(d) ?: return
        try {
            val buf = ByteArray(2)
            val n = c.controlTransfer(0xC0, AOA_GET_PROTOCOL, 0, 0, buf, 2, 1_000)
            val version = if (n == 2) (buf[0].toInt() and 0xFF) or ((buf[1].toInt() and 0xFF) shl 8) else 0
            if (version < 1) { AppLog.i("gd", "usb: ${d.productName} does not speak AOA"); switched += d.deviceName; return }
            val strings = listOf(MANUFACTURER, MODEL, "GlassDrive-Empfänger im Auto", "1", "", "glassdrive")
            strings.forEachIndexed { idx, s ->
                val b = (s + "\u0000").toByteArray(Charsets.UTF_8)
                c.controlTransfer(0x40, AOA_SEND_STRING, 0, idx, b, b.size, 1_000)
            }
            c.controlTransfer(0x40, AOA_START, 0, 0, null, 0, 1_000)
            switched += d.deviceName
            AppLog.i("gd", "usb: ${d.manufacturerName} ${d.productName} switched to accessory mode (AOA $version)")
        } finally {
            c.close()
        }
    }

    private fun open(d: UsbDevice) {
        if (!permitted(d)) return
        val c = usb?.openDevice(d) ?: return
        val itf = d.getInterface(0)
        var epIn: UsbEndpoint? = null; var epOut: UsbEndpoint? = null
        for (i in 0 until itf.endpointCount) {
            val e = itf.getEndpoint(i)
            if (e.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
            if (e.direction == UsbConstants.USB_DIR_IN) epIn = e else epOut = e
        }
        if (epIn == null || epOut == null || !c.claimInterface(itf, true)) {
            AppLog.w("gd", "usb: accessory without usable bulk endpoints"); c.close(); return
        }
        val conn = UsbConn(d, c, epIn, epOut)
        active = conn
        AppLog.i("gd", "usb: phone connected in accessory mode")
        thread(name = "gd-usb", isDaemon = true) {
            try { onConn(conn) } finally { if (active === conn) active = null; conn.close() }
        }
    }

    /** Stream over the two bulk endpoints. */
    class UsbConn(val device: UsbDevice, private val c: UsbDeviceConnection, private val epIn: UsbEndpoint, private val epOut: UsbEndpoint) : GdConn {
        @Volatile private var open = true
        override val kind = "USB"
        override val detail = device.productName ?: "USB"

        override val input: InputStream = object : InputStream() {
            private val buf = ByteArray(16 * 1024)
            private var pos = 0; private var end = 0
            private fun fill(): Boolean {
                while (open) {
                    val n = c.bulkTransfer(epIn, buf, buf.size, 1_000)
                    if (n > 0) { pos = 0; end = n; return true }
                    if (n < 0 && !open) break
                    // n < 0 also on timeout: the phone pings every second, so keep waiting
                }
                return false
            }
            override fun read(): Int { if (pos >= end && !fill()) return -1; return buf[pos++].toInt() and 0xFF }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                if (pos >= end && !fill()) return -1
                val n = minOf(len, end - pos)
                System.arraycopy(buf, pos, b, off, n); pos += n
                return n
            }
        }

        override val output: OutputStream = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            @Synchronized override fun write(b: ByteArray, off: Int, len: Int) {
                var o = off; var left = len
                while (left > 0) {
                    if (!open) throw IOException("usb closed")
                    val chunk = minOf(left, 16 * 1024)
                    val n = c.bulkTransfer(epOut, b, o, chunk, 2_000)
                    if (n < 0) throw IOException("usb write failed")
                    o += n; left -= n
                }
            }
        }

        override fun close() {
            if (!open) return
            open = false
            runCatching { c.close() }
        }
    }

    companion object {
        const val MANUFACTURER = "NeoKit"
        const val MODEL = "GlassDrive Radio"
        private const val GOOGLE = 0x18D1
        private val ACCESSORY_PIDS = intArrayOf(0x2D00, 0x2D01)
        private const val AOA_GET_PROTOCOL = 51
        private const val AOA_SEND_STRING = 52
        private const val AOA_START = 53
    }
}
