package app.neokit.obd

import java.io.IOException

/**
 * Byte link to an ELM327 adapter (Bluetooth SPP, WLAN TCP or the simulator). Blocking calls,
 * used only from the OBD thread.
 */
interface ElmTransport {
    val name: String
    @Throws(IOException::class) fun open()
    @Throws(IOException::class) fun write(cmd: String)
    /** Text up to the '>' prompt (without it); throws [ElmTimeout] when no prompt came in time. */
    @Throws(IOException::class) fun readUntilPrompt(timeoutMs: Long): String
    fun close()
}

class ElmTimeout(msg: String) : IOException(msg)

/** Values the app reads (mode 01 PIDs plus the adapter's voltage input). */
enum class Pid(val code: Int, val label: String, val unit: String, val fast: Boolean) {
    LOAD(0x04, "Motorlast", "%", false),
    COOLANT(0x05, "Kühlmittel", "°C", false),
    MAP(0x0B, "Saugrohrdruck", "kPa", true),
    RPM(0x0C, "Drehzahl", "1/min", true),
    SPEED(0x0D, "Geschwindigkeit", "km/h", true),
    IAT(0x0F, "Ansaugluft", "°C", false),
    MAF(0x10, "Luftmasse", "g/s", true),
    THROTTLE(0x11, "Drosselklappe", "%", true),
    FUEL_RATE(0x5E, "Kraftstoffrate", "l/h", true),
    VOLTAGE(-1, "Batterie", "V", false);   // ATRV, no PID

    val cmd: String get() = if (code < 0) "ATRV" else "01%02X".format(code)

    companion object {
        fun of(code: Int) = entries.firstOrNull { it.code == code }
    }
}

/** Parsing of ELM327 answers. Works with and without spaces (ATS0) and ignores echo/status lines. */
object ElmParser {
    private val noise = listOf("SEARCHING...", "BUS INIT", "OK")

    /** Error words of the ELM327; null = answer looks like data. */
    fun error(raw: String): String? {
        val t = raw.uppercase()
        return listOf("NO DATA", "UNABLE TO CONNECT", "CAN ERROR", "BUS ERROR", "BUS BUSY", "STOPPED", "FB ERROR",
            "DATA ERROR", "BUFFER FULL", "ERR", "?").firstOrNull { e -> t.lines().any { it.trim().startsWith(e) } }
    }

    /** Hex bytes of the first line that answers [mode] (e.g. 0x41) and [pid], without mode and pid. */
    fun data(raw: String, mode: Int, pid: Int?): IntArray? {
        for (line in raw.lines()) {
            val l = line.trim()
            if (l.isEmpty() || noise.any { l.uppercase().startsWith(it) }) continue
            val hex = l.replace(" ", "").let { if (it.length > 2 && it[1] == ':') it.substring(2) else it }   // multi-frame "0:"
            if (hex.length % 2 != 0 || !hex.all { it.isDigit() || it.uppercaseChar() in 'A'..'F' }) continue
            val b = IntArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16) }
            if (b.isEmpty() || b[0] != mode) continue
            if (pid == null) return b.copyOfRange(1, b.size)
            if (b.size >= 2 && b[1] == pid) return b.copyOfRange(2, b.size)
        }
        return null
    }

    /** Value of a mode 01 answer, SAE J1979 formulas. */
    fun value(p: Pid, d: IntArray): Float? {
        fun a() = d[0].toFloat()
        fun b() = d[1].toFloat()
        return runCatching {
            when (p) {
                Pid.LOAD, Pid.THROTTLE -> a() * 100f / 255f
                Pid.COOLANT, Pid.IAT -> a() - 40f
                Pid.MAP, Pid.SPEED -> a()
                Pid.RPM -> (a() * 256f + b()) / 4f
                Pid.MAF -> (a() * 256f + b()) / 100f
                Pid.FUEL_RATE -> (a() * 256f + b()) / 20f
                Pid.VOLTAGE -> null
            }
        }.getOrNull()
    }

    /** PID 0142 control module voltage, (256A+B)/1000; the ECU measures it, more exact than the adapter. */
    fun moduleVoltage(d: IntArray): Float? = if (d.size >= 2) ((d[0] * 256 + d[1]) / 1000f).takeIf { it in 5f..20f } else null

    /** "12.6V" → 12.6 */
    fun voltage(raw: String): Float? = Regex("(\\d{1,2}\\.\\d)\\s*V").find(raw.uppercase())?.groupValues?.get(1)?.toFloatOrNull()

    /** Supported PIDs from the answers to 0100, 0120, 0140 (bit masks, MSB = first PID of the block). */
    fun supported(block: Int, d: IntArray): Set<Int> {
        val s = HashSet<Int>()
        for (i in 0 until minOf(4, d.size)) for (bit in 0 until 8)
            if (d[i] and (0x80 shr bit) != 0) s += block + i * 8 + bit + 1
        return s
    }

    /**
     * Trouble codes from a mode 03/07 answer. On CAN the first byte is the number of codes; on older
     * buses the data is just pairs (padded with 00 00).
     */
    fun dtcs(raw: String, mode: Int, can: Boolean): List<String> {
        val out = ArrayList<String>()
        // CAN multi-frame answer: "00A" length line, then "0: ..", "1: .." → one line
        val frames = raw.lines().map { it.trim() }.filter { Regex("^[0-9A-F]:").containsMatchIn(it.uppercase()) }
        val text = if (frames.isNotEmpty()) frames.joinToString("") { it.substring(2).replace(" ", "") } else raw
        for (line in text.lines()) {
            var d = data(line, 0x40 + mode, null) ?: continue
            if (can && d.isNotEmpty()) d = d.copyOfRange(1, d.size)
            var i = 0
            while (i + 1 < d.size) {
                val a = d[i]; val b = d[i + 1]
                if (a != 0 || b != 0) out += dtc(a, b)
                i += 2
            }
        }
        return out.distinct()
    }

    fun dtc(a: Int, b: Int): String {
        val sys = "PCBU"[(a shr 6) and 3]
        return "%c%d%X%02X".format(sys, (a shr 4) and 3, a and 0x0F, b)
    }
}

/** Plain-language texts: SAE J2012 generic codes the app knows, otherwise the code's area. */
object DtcText {
    private val known = mapOf(
        "P0100" to "Luftmassenmesser – Stromkreis", "P0101" to "Luftmassenmesser – Messbereich/Funktion",
        "P0102" to "Luftmassenmesser – Signal zu niedrig", "P0103" to "Luftmassenmesser – Signal zu hoch",
        "P0110" to "Ansauglufttemperatur-Sensor – Stromkreis", "P0115" to "Kühlmitteltemperatur-Sensor – Stromkreis",
        "P0116" to "Kühlmitteltemperatur-Sensor – Messbereich/Funktion", "P0117" to "Kühlmitteltemperatur-Sensor – Signal zu niedrig",
        "P0118" to "Kühlmitteltemperatur-Sensor – Signal zu hoch", "P0120" to "Drosselklappensensor – Stromkreis",
        "P0128" to "Kühlmitteltemperatur unter Thermostat-Regeltemperatur", "P0130" to "Lambdasonde (Bank 1, Sonde 1) – Stromkreis",
        "P0133" to "Lambdasonde (Bank 1, Sonde 1) – langsame Reaktion", "P0135" to "Lambdasonde (Bank 1, Sonde 1) – Heizung",
        "P0141" to "Lambdasonde (Bank 1, Sonde 2) – Heizung", "P0171" to "Gemisch zu mager (Bank 1)",
        "P0172" to "Gemisch zu fett (Bank 1)", "P0174" to "Gemisch zu mager (Bank 2)", "P0175" to "Gemisch zu fett (Bank 2)",
        "P0300" to "Zufällige/mehrfache Zündaussetzer", "P0301" to "Zündaussetzer Zylinder 1", "P0302" to "Zündaussetzer Zylinder 2",
        "P0303" to "Zündaussetzer Zylinder 3", "P0304" to "Zündaussetzer Zylinder 4", "P0305" to "Zündaussetzer Zylinder 5",
        "P0306" to "Zündaussetzer Zylinder 6", "P0325" to "Klopfsensor 1 – Stromkreis", "P0335" to "Kurbelwellensensor – Stromkreis",
        "P0340" to "Nockenwellensensor – Stromkreis", "P0400" to "Abgasrückführung – Durchfluss",
        "P0401" to "Abgasrückführung – Durchfluss zu gering", "P0420" to "Katalysator Wirkungsgrad unter Schwelle (Bank 1)",
        "P0430" to "Katalysator Wirkungsgrad unter Schwelle (Bank 2)", "P0440" to "Tankentlüftung – Fehlfunktion",
        "P0441" to "Tankentlüftung – falscher Spüldurchfluss", "P0442" to "Tankentlüftung – kleines Leck",
        "P0455" to "Tankentlüftung – großes Leck", "P0456" to "Tankentlüftung – sehr kleines Leck",
        "P0500" to "Geschwindigkeitssensor – Fehlfunktion", "P0505" to "Leerlaufregelung – Fehlfunktion",
        "P0562" to "Bordnetzspannung zu niedrig", "P0563" to "Bordnetzspannung zu hoch",
        "P0700" to "Getriebesteuerung meldet Fehler",
    )

    fun of(code: String): String = known[code] ?: area(code)

    private fun area(c: String): String {
        if (c.length != 5) return "Unbekannter Code"
        val maker = c[1] == '1' || c[1] == '3'
        val sys = when (c[0]) { 'P' -> "Antrieb"; 'C' -> "Fahrwerk"; 'B' -> "Karosserie"; else -> "Netzwerk" }
        val sub = if (c[0] == 'P') when (c[2]) {
            '0', '1', '2' -> "Gemisch/Luftzufuhr"; '3' -> "Zündung/Aussetzer"; '4' -> "Abgasregelung"
            '5' -> "Geschwindigkeit/Leerlauf"; '6' -> "Steuergerät/Ausgänge"; '7', '8', '9' -> "Getriebe"; else -> "Hybrid/sonstiges"
        } else ""
        return (if (maker) "Herstellerspezifisch, " else "") + sys + if (sub.isNotEmpty()) " – $sub" else ""
    }
}

/**
 * Fuel use estimate (decided in docs/entscheidungen.md):
 * - fuel rate PID 0x5E when the car reports it (exact, any fuel);
 * - petrol: from air mass (MAF) at stoichiometric 14.7:1, density 745 g/l; without MAF from intake
 *   pressure, air temperature, rpm and the engine size (speed-density, volumetric efficiency 0.85);
 * - diesel without fuel rate: no estimate (diesel runs lean with changing air ratio, air mass says too little).
 */
class FuelModel(val diesel: Boolean, val displacementL: Float) {
    fun litresPerHour(v: Map<Pid, Float>): Float? {
        v[Pid.FUEL_RATE]?.let { return it }
        if (diesel) return null
        val maf = v[Pid.MAF] ?: speedDensityMaf(v) ?: return null
        return maf * 3600f / (14.7f * 745f)
    }

    private fun speedDensityMaf(v: Map<Pid, Float>): Float? {
        val map = v[Pid.MAP] ?: return null; val rpm = v[Pid.RPM] ?: return null; val iat = v[Pid.IAT] ?: 20f
        if (displacementL <= 0f) return null
        // air mass g/s = p·V·n / (R·T): kPa, litres per second, 28.97 g/mol, R = 8.314
        val litresPerS = displacementL * rpm / 120f * 0.85f
        return map * litresPerS * 28.97f / (8.314f * (iat + 273.15f))
    }

    /** l/100 km at [kmh]; null below walking pace. */
    fun per100(v: Map<Pid, Float>, kmh: Float): Float? {
        val lph = litresPerHour(v) ?: return null
        return if (kmh < 5f) null else lph / kmh * 100f
    }

    /**
     * Estimated engine output (kW): fuel per hour × energy per litre × efficiency. Petrol: ~32 MJ/l,
     * mean efficiency ~30 % → ~2.7 kW per l/h; diesel: ~35.7 MJ/l, ~35 % → ~3.4. A rough figure for
     * the graph on the OBD2 page, not a measurement; diesel only when the car reports fuel rate.
     */
    fun powerKw(v: Map<Pid, Float>): Float? {
        val lph = litresPerHour(v) ?: return null
        return if (diesel) lph * 3.4f else lph * 2.7f
    }
}
