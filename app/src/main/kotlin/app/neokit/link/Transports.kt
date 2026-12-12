package app.neokit.link

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.ParcelFileDescriptor
import app.neokit.core.AppLog
import app.neokit.protocol.H264
import app.neokit.protocol.MockDongle
import app.neokit.protocol.Wire
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.InetSocketAddress
import java.net.Socket

/** An open byte pipe to the dongle that the native core reads/writes by fd. */
class OpenLink(val fd: Int, val epIn: Int, val epOut: Int, val kind: Int, val description: String)

sealed class OpenResult {
    class Ok(val link: OpenLink) : OpenResult()
    object NoDevice : OpenResult()
    object NoPermission : OpenResult()
    class Failed(val reason: String) : OpenResult()
}

interface Transport {
    val name: String
    fun present(): Boolean
    fun open(): OpenResult
    fun close()
}

class UsbTransport(private val ctx: Context) : Transport {
    override val name = "usb"
    private val usb = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
    private var conn: UsbDeviceConnection? = null
    private var intf: UsbInterface? = null

    fun hasPermission(dev: UsbDevice): Boolean = usb.hasPermission(dev)

    fun find(): UsbDevice? = usb.deviceList.values.firstOrNull {
        it.vendorId == Wire.USB_VENDOR && it.productId in Wire.USB_PRODUCTS
    }

    override fun present() = find() != null

    fun requestPermission(dev: UsbDevice) {
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val pi = PendingIntent.getBroadcast(ctx, 0, Intent(ACTION_PERMISSION).setPackage(ctx.packageName), flags)
        usb.requestPermission(dev, pi)
    }

    override fun open(): OpenResult {
        val dev = find() ?: return OpenResult.NoDevice
        if (!usb.hasPermission(dev)) return OpenResult.NoPermission
        val c = usb.openDevice(dev) ?: return OpenResult.Failed("openDevice returned null")
        // the dongle exposes one vendor interface with a bulk IN and a bulk OUT endpoint
        var chosen: UsbInterface? = null
        var epIn: UsbEndpoint? = null
        var epOut: UsbEndpoint? = null
        for (i in 0 until dev.interfaceCount) {
            val itf = dev.getInterface(i)
            var inn: UsbEndpoint? = null
            var out: UsbEndpoint? = null
            for (e in 0 until itf.endpointCount) {
                val ep = itf.getEndpoint(e)
                if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                if (ep.direction == UsbConstants.USB_DIR_IN) inn = ep else out = ep
            }
            if (inn != null && out != null) { chosen = itf; epIn = inn; epOut = out; break }
        }
        if (chosen == null || epIn == null || epOut == null) {
            c.close()
            return OpenResult.Failed("no bulk endpoints")
        }
        if (!c.claimInterface(chosen, true)) {
            c.close()
            return OpenResult.Failed("claimInterface failed")
        }
        conn = c
        intf = chosen
        val desc = "%04x:%04x %s %s serial=%s usb=%s".format(
            dev.vendorId, dev.productId, dev.manufacturerName ?: "", dev.productName ?: "",
            runCatching { dev.serialNumber }.getOrNull() ?: "?", if (Build.VERSION.SDK_INT >= 23) dev.version else "?")
        return OpenResult.Ok(OpenLink(c.fileDescriptor, epIn.address, epOut.address, NativeLink.KIND_USB, desc))
    }

    override fun close() {
        val c = conn ?: return
        intf?.let { runCatching { c.releaseInterface(it) } }
        runCatching { c.close() }
        conn = null
        intf = null
    }

    companion object {
        const val ACTION_PERMISSION = "app.neokit.USB_PERMISSION"
    }
}

/** Dongle on the PC (tools/pc/neokit_pc.py bridge) reached via `adb reverse tcp:7788 tcp:7788`. */
class BridgeTransport(private val port: Int) : Transport {
    override val name = "bridge"
    private var socket: Socket? = null
    private var pfd: ParcelFileDescriptor? = null

    override fun present() = true

    override fun open(): OpenResult = try {
        val s = Socket()
        s.tcpNoDelay = true
        s.connect(InetSocketAddress("127.0.0.1", port), 2000)
        val p = ParcelFileDescriptor.fromSocket(s)
        socket = s
        pfd = p
        OpenResult.Ok(OpenLink(p.fd, 0, 0, NativeLink.KIND_STREAM, "PC bridge 127.0.0.1:$port"))
    } catch (e: Exception) {
        OpenResult.Failed("bridge: $e")
    }

    override fun close() {
        runCatching { pfd?.close() }
        runCatching { socket?.close() }
        pfd = null
        socket = null
    }
}

/** In-process dongle simulator (protocol MockDongle) on a socket pair: test video + test tones. */
class MockTransport(private val ctx: Context) : Transport {
    override val name = "mock"
    private var pair: Array<ParcelFileDescriptor>? = null
    private var mock: MockDongle? = null

    override fun present() = true

    override fun open(): OpenResult {
        val bytes = try {
            ctx.assets.open("mock/mock.h264").use { it.readBytes() }
        } catch (e: Exception) {
            return OpenResult.Failed("mock video missing: $e")
        }
        val aus = H264.accessUnits(bytes)
        if (aus.isEmpty()) return OpenResult.Failed("mock video has no frames")
        val p = ParcelFileDescriptor.createSocketPair()
        pair = p
        val out = FileOutputStream(p[1].fileDescriptor)
        val m = MockDongle(out, aus, MOCK_W, MOCK_H, log = { AppLog.i("mock", it) })
        mock = m
        Thread({ m.runHostReader(FileInputStream(p[1].fileDescriptor)) }, "mock-host-reader").apply { isDaemon = true; start() }
        return OpenResult.Ok(OpenLink(p[0].fd, 0, 0, NativeLink.KIND_STREAM, "Mock-Dongle (${aus.size} frames)"))
    }

    override fun close() {
        mock?.stop()
        pair?.forEach { runCatching { it.close() } }
        pair = null
        mock = null
    }

    companion object {
        const val MOCK_W = 1280
        const val MOCK_H = 720
    }
}
