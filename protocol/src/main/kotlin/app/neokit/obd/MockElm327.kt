package app.neokit.obd

import java.io.IOException
import kotlin.math.sin
import kotlin.random.Random

/**
 * Simulated ELM327 with a car behind it (CAN 11 bit, protocol 6): a drive cycle for rpm and speed,
 * warming coolant, stored trouble codes, and faults: occasional NO DATA, missing prompt (timeout),
 * dropped link after [dropAfter] commands. Used for development without an adapter and in tests.
 */
class MockElm327(
    private val clock: () -> Long = { System.currentTimeMillis() },
    var noDataRate: Float = 0.02f,
    var timeoutRate: Float = 0.0f,
    var dropAfter: Int = -1,
    var dtcs: MutableList<String> = mutableListOf("P0171", "P0420", "P0301"),
    var hasMaf: Boolean = true,
    var ignitionOn: Boolean = true,
    seed: Int = 7,
) : ElmTransport {
    override val name = "Simulator"
    private val rnd = Random(seed)
    private var open = false
    private var echo = true
    private var spaces = true
    private var answer = ""
    private var sent = 0
    private val start = clock()
    var cleared = 0; private set
    var lowPower = false; private set

    override fun open() { open = true; sent = 0; lowPower = false }
    override fun close() { open = false }

    override fun write(cmd: String) {
        if (!open) throw IOException("Simulator: nicht verbunden")
        sent++
        if (dropAfter in 1..sent) { open = false; throw IOException("Simulator: Verbindung abgebrochen") }
        val c = cmd.trim().uppercase().replace(" ", "")
        val body = respond(c)
        answer = (if (echo) "$c\r" else "") + body + "\r\r"
    }

    override fun readUntilPrompt(timeoutMs: Long): String {
        if (!open) throw IOException("Simulator: nicht verbunden")
        if (rnd.nextFloat() < timeoutRate) throw ElmTimeout("Simulator: keine Antwort")
        val a = answer; answer = ""
        return if (echo) a.substringAfter('\r') else a
    }

    private fun hex(vararg b: Int) = b.joinToString(if (spaces) " " else "") { "%02X".format(it and 0xFF) }

    private fun respond(c: String): String {
        when {
            c == "ATZ" -> { echo = true; spaces = true; return "\rELM327 v1.5" }
            c == "ATE0" -> { echo = false; return "OK" }
            c == "ATS0" -> { spaces = false; return "OK" }
            c == "ATDPN" -> return "A6"
            c == "ATRV" -> return "%.1fV".format(java.util.Locale.ROOT, if (ignitionOn) 14.1 + rnd.nextDouble() * 0.3 else 12.4)
            c == "ATLP" -> { lowPower = true; return "OK" }
            c.startsWith("AT") -> return "OK"
        }
        if (!ignitionOn) return "UNABLE TO CONNECT"
        if (c.startsWith("01") && rnd.nextFloat() < noDataRate) return "NO DATA"
        val s = (clock() - start) / 1000.0
        // drive cycle: 10 s standing (traffic light), then 60 s 0 → ~110 km/h → 0
        val ph = s % 70.0
        val speed = if (ph < 10) 0.0 else (55 + 55 * sin((ph - 10) / 60.0 * 2 * Math.PI - Math.PI / 2)).coerceIn(0.0, 200.0)
        val rpm = if (speed < 1) 800.0 else 900 + speed * 28 + 300 * sin(s)
        val coolant = (20 + s * 1.5).coerceAtMost(90.0)
        return when (c) {
            "0100" -> hex(0x41, 0x00, 0x18, if (hasMaf) 0x3B else 0x3A, 0x80, 0x13)   // 04 05 0B 0C 0D 0F (10) 11 1C 1F 20
            "0120" -> hex(0x41, 0x20, 0x00, 0x00, 0x00, 0x01)                       // 40 supported
            "0140" -> hex(0x41, 0x40, 0x40, 0x00, 0x00, 0x00)                       // 42 only (no 5E)
            "0104" -> hex(0x41, 0x04, (30 + speed / 2).toInt() * 255 / 100)
            "0105" -> hex(0x41, 0x05, coolant.toInt() + 40)
            "010B" -> hex(0x41, 0x0B, (35 + speed / 2).toInt())
            "010C" -> (rpm * 4).toInt().let { hex(0x41, 0x0C, it shr 8, it) }
            "010D" -> hex(0x41, 0x0D, speed.toInt())
            "010F" -> hex(0x41, 0x0F, 25 + 40)
            "0110" -> if (!hasMaf) "NO DATA" else ((2.5 + speed * 0.25) * 100).toInt().let { hex(0x41, 0x10, it shr 8, it) }
            "0111" -> hex(0x41, 0x11, (15 + speed / 3).toInt() * 255 / 100)
            "03" -> dtcFrames(0x43)
            "07" -> hex(0x47, 0x00)
            "04" -> { dtcs.clear(); cleared++; hex(0x44) }
            else -> "NO DATA"
        }
    }

    /** Stored codes in CAN format: count byte, then pairs; more than 2 codes → multi-frame. */
    private fun dtcFrames(mode: Int): String {
        val bytes = ArrayList<Int>()
        bytes += mode; bytes += dtcs.size
        for (d in dtcs) {
            val sys = "PCBU".indexOf(d[0])
            val a = (sys shl 6) or (d[1].digitToInt() shl 4) or d[2].digitToInt(16)
            bytes += a; bytes += d.substring(3).toInt(16)
        }
        if (bytes.size <= 7) return hex(*bytes.toIntArray())
        val sb = StringBuilder("%03X\r".format(bytes.size))
        var i = 0; var n = 0
        while (i < bytes.size) {
            val chunk = bytes.subList(i, minOf(bytes.size, i + if (n == 0) 6 else 7))
            sb.append("$n: ").append(hex(*chunk.toIntArray())).append('\r')
            i += chunk.size; n++
        }
        return sb.toString().trimEnd()
    }
}
