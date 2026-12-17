package app.neokit.obd

import java.io.IOException

/**
 * One OBD2 session on its own thread: init, support query, then polling only the supported values.
 * Fast values (rpm, speed, throttle, air) every round, slow ones (temperatures, load, voltage) every
 * [slowEvery] rounds. Only reading commands are sent; clearing codes needs [clearDtcs] with
 * confirmed = true (double confirmation in the UI). Reconnects with growing pauses after errors.
 */
class ObdSession(
    private val transportFactory: () -> ElmTransport,
    private val listener: Listener,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val now: () -> Long = { System.currentTimeMillis() },
) {
    enum class State { STOPPED, CONNECTING, INIT, RUNNING, RECONNECT_WAIT, FAILED }

    interface Listener {
        fun state(s: State, detail: String)
        fun values(v: Map<Pid, Float>)
        fun log(line: String) {}
    }

    @Volatile var state = State.STOPPED; private set
    @Volatile var supported: Set<Pid> = emptySet(); private set
    /** The ECU reports its supply voltage (PID 42): read that instead of the adapter's ATRV, cheap adapters read 1–2 V high. */
    @Volatile var ecuVoltage = false; private set
    @Volatile var protocol = ""; private set
    @Volatile var queriesPerSecond = 0f; private set
    @Volatile var lastError = ""; private set
    val values = HashMap<Pid, Float>()

    /** Minimum time per polling round: 250 ms while values are on screen, 1000 ms otherwise (set by the app). */
    @Volatile var minRoundMs = 250L
    var slowEvery = 10
    var timeoutMs = 1500L
    var maxAttempts = Int.MAX_VALUE

    private var t: ElmTransport? = null
    @Volatile private var running = false
    private var thread: Thread? = null
    private val pending = java.util.concurrent.LinkedBlockingQueue<() -> Unit>()

    fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "neokit-obd").apply { isDaemon = true; start() }
    }

    /** Stops polling and puts the adapter to sleep (AT LP), so it does not keep the car's bus busy. */
    fun stop() {
        running = false
        thread?.interrupt()
        thread?.join(3000)
        thread = null
        setState(State.STOPPED, "")
    }

    /** Runs on the OBD thread between two rounds; [done] gets the codes or an error text. */
    fun readDtcs(done: (List<String>?, List<String>?, String?) -> Unit) {
        pending += {
            try {
                val can = protocol.toIntOrNull()?.let { it in 6..9 } ?: true
                val stored = ElmParser.dtcs(cmd("03", 4000).also { e -> ElmParser.error(e)?.takeIf { it != "NO DATA" }?.let { throw IOException(it) } }, 3, can)
                val pend = ElmParser.dtcs(cmd("07", 4000), 7, can)
                done(stored, pend, null)
            } catch (e: Exception) { done(null, null, e.message ?: "Fehler") }
        }
    }

    /** Mode 04: clears stored codes and the check engine light. Only with [confirmed] (UI asked twice). */
    fun clearDtcs(confirmed: Boolean, done: (Boolean, String) -> Unit) {
        if (!confirmed) { done(false, "nicht bestätigt"); return }
        pending += {
            try {
                val r = cmd("04", 5000)
                val err = ElmParser.error(r)
                done(err == null && r.replace(" ", "").contains("44"), err ?: "ok")
            } catch (e: Exception) { done(false, e.message ?: "Fehler") }
        }
    }

    private fun setState(s: State, d: String) { state = s; listener.state(s, d) }

    private fun loop() {
        var attempt = 0
        while (running) {
            try {
                setState(State.CONNECTING, "")
                val tr = transportFactory()
                t = tr
                tr.open()
                setState(State.INIT, tr.name)
                init()
                attempt = 0
                setState(State.RUNNING, "${supported.size} Werte")
                poll()
            } catch (e: InterruptedException) {
                break
            } catch (e: Exception) {
                // any failure (also SecurityException etc. from the platform) must only mean "retry", never a crash
                lastError = e.message ?: e.javaClass.simpleName
                listener.log("error: $lastError")
            } finally {
                t?.let { tr -> if (!running) runCatching { tr.write("ATLP") }; tr.close() }
                t = null
            }
            if (!running) break
            attempt++
            if (attempt >= maxAttempts) { setState(State.FAILED, lastError); running = false; break }
            val wait = minOf(30_000L, 1000L shl minOf(attempt - 1, 5))
            setState(State.RECONNECT_WAIT, "${lastError} – neuer Versuch in ${wait / 1000} s")
            try { sleep(wait) } catch (e: InterruptedException) { break }
        }
        if (state != State.FAILED) setState(State.STOPPED, "")
    }

    private val allowed = listOf("AT", "01", "03", "04", "07")

    private fun cmd(c: String, timeout: Long = timeoutMs): String {
        require(allowed.any { c.uppercase().startsWith(it) }) { "command not allowed: $c" }   // read only
        val tr = t ?: throw IOException("nicht verbunden")
        tr.write(c)
        val r = tr.readUntilPrompt(timeout)
        listener.log("$c -> ${r.replace("\r", " ").replace("\n", " ").trim()}")
        return r
    }

    private fun init() {
        cmd("ATZ", 3000)                   // reset; answers "ELM327 v1.5"
        for (c in listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATAT1", "ATSP0")) cmd(c)
        // first query triggers the bus search; can take several seconds
        val first = cmd("0100", 10_000)
        ElmParser.error(first)?.let { throw IOException("Fahrzeug antwortet nicht ($it)") }
        val sup = HashSet<Int>()
        ElmParser.data(first, 0x41, 0x00)?.let { sup += ElmParser.supported(0, it) }
        for (block in listOf(0x20, 0x40)) if (sup.contains(block)) {
            ElmParser.data(cmd("01%02X".format(block)), 0x41, block)?.let { sup += ElmParser.supported(block, it) }
        }
        protocol = cmd("ATDPN").trim().removePrefix("A")
        ecuVoltage = 0x42 in sup
        supported = Pid.entries.filter { it.code < 0 || it.code in sup }.toSet()
        listener.log("supported: ${supported.joinToString { it.name }} protocol=$protocol")
    }

    private fun poll() {
        var round = 0
        var timeouts = 0
        var count = 0
        var windowStart = now()
        while (running) {
            val roundStart = now()
            while (true) { val job = pending.poll() ?: break; job() }
            val slow = round % slowEvery == 0
            for (p in supported) {
                if (!p.fast && !slow) continue
                try {
                    val r = cmd(if (p == Pid.VOLTAGE && ecuVoltage) "0142" else p.cmd)
                    count++
                    timeouts = 0
                    val v = if (p == Pid.VOLTAGE && ecuVoltage) (ElmParser.data(r, 0x41, 0x42)?.let { ElmParser.moduleVoltage(it) } ?: ElmParser.voltage(cmd("ATRV")))
                        else if (p == Pid.VOLTAGE) ElmParser.voltage(r) else ElmParser.data(r, 0x41, p.code)?.let { ElmParser.value(p, it) }
                    if (v != null) values[p] = v
                    else if (ElmParser.error(r) == "UNABLE TO CONNECT") throw IOException("Zündung aus? (UNABLE TO CONNECT)")
                } catch (e: ElmTimeout) {
                    if (++timeouts >= 3) throw IOException("Adapter antwortet nicht (3× Zeitüberschreitung)")
                }
            }
            listener.values(HashMap(values))
            round++
            val el = now() - windowStart
            if (el >= 2000) { queriesPerSecond = count * 1000f / el; count = 0; windowStart = now() }
            sleep(maxOf(20L, minRoundMs - (now() - roundStart)))
        }
    }
}
