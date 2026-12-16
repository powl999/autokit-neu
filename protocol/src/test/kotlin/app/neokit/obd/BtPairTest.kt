package app.neokit.obd

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

private const val ADDR = "12:34:56:78:9A:BC"

/**
 * Gefälschtes Bluetooth-Gerät: alle Ergebnisse sind scriptbar, jede Aufruffolge
 * wird in `calls` mitgeschrieben. Damit prüft die Suite die Reihenfolge
 * (Suche beenden VOR Koppeln/Verbinden) und die Reaktion auf jeden Fehlerpfad.
 */
private class FakeGateway(
    var missing: List<String> = emptyList(),
    var btOn: Boolean = true,
    var locOn: Boolean = true,
    var discovering: Boolean = false,
    var device: PairDevice? = PairDevice(ADDR, "OBDII", false, null),
    var bondStateNow: BondState = BondState.NONE,
    var createBondOk: Boolean = true,
    var offerPinOk: Boolean = true,
    val bondWaits: ArrayDeque<BondWait> = ArrayDeque(),
    val connResults: ArrayDeque<ConnResult> = ArrayDeque(),
    var verify: VerifyResult = VerifyResult(true, "ELM327 v1.5", 4),
    var rememberedPin: String? = null,
    var rememberedPath: ConnectPath? = null,
) : BtPairGateway {
    val calls = mutableListOf<String>()

    override fun missingPermissions(): List<String> {
        calls += "missingPermissions"
        return missing
    }

    override fun bluetoothOn(): Boolean {
        calls += "bluetoothOn"
        return btOn
    }

    override fun locationOn(): Boolean {
        calls += "locationOn"
        return locOn
    }

    override fun discovering(): Boolean {
        calls += "discovering"
        return discovering
    }

    override fun cancelDiscovery() {
        calls += "cancelDiscovery"
        discovering = false
    }

    override fun devices(): List<PairDevice> {
        calls += "devices"
        return listOfNotNull(device)
    }

    override fun bondState(address: String): BondState {
        calls += "bondState"
        return bondStateNow
    }

    override fun createBond(address: String): Boolean {
        calls += "createBond"
        return createBondOk
    }

    override fun offerPin(address: String, pin: String): Boolean {
        calls += "offerPin:$pin"
        return offerPinOk
    }

    override fun waitBond(address: String, timeoutMs: Long, stuckMs: Long): BondWait {
        calls += "waitBond"
        return if (bondWaits.isEmpty()) BondWait.BONDED else bondWaits.removeFirst()
    }

    override fun removeBond(address: String): Boolean {
        calls += "removeBond"
        bondStateNow = BondState.NONE
        return true
    }

    override fun connect(address: String, path: ConnectPath, timeoutMs: Long): ConnResult {
        calls += "connect:${path.id}"
        return if (connResults.isEmpty()) ConnResult(true, 5, null) else connResults.removeFirst()
    }

    override fun verify(address: String): VerifyResult {
        calls += "verify"
        return verify
    }

    override fun recall(address: String): Pair<String?, ConnectPath?> {
        calls += "recall"
        return rememberedPin to rememberedPath
    }

    override fun remember(address: String, pin: String, path: ConnectPath) {
        calls += "remember:$pin/${path.id}"
        rememberedPin = pin
        rememberedPath = path
    }
}

/** Liest den Automaten mit aufzeichnendem Log und ohne echte Wartezeit. */
private fun drive(gw: FakeGateway, log: MutableList<String>, attempts: Int = 3): PairOutcome {
    val flow = ObdPairFlow(gw, { log += it }, attempts = attempts, sleep = {})
    return flow.run(ADDR)
}

class BtPairFlowTest {
    // ---- 1. Berechtigung fehlt: Abbruch, kein Koppelversuch ----
    @Test
    fun missingPermissionAbortsBeforeAnyBonding() {
        val gw = FakeGateway(missing = listOf("BLUETOOTH_CONNECT"))
        val log = mutableListOf<String>()
        val out = drive(gw, log)
        val f = assertIs<PairOutcome.Failure>(out)
        assertEquals(PairFailReason.NO_PERMISSIONS, f.reason)
        assertEquals(PairState.PERMISSIONS, f.state)
        assertTrue("createBond" !in gw.calls, "Ohne Berechtigung darf nicht gekoppelt werden")
        assertTrue("offerPin" !in gw.calls)
        assertTrue(log.any { it.contains("Berechtigung fehlt") })
    }

    // ---- 2. Bluetooth aus: eigene Meldung ----
    @Test
    fun bluetoothOffIsItsOwnMessage() {
        val gw = FakeGateway(btOn = false)
        val out = drive(gw, mutableListOf())
        val f = assertIs<PairOutcome.Failure>(out)
        assertEquals(PairFailReason.BT_OFF, f.reason)
        assertTrue("createBond" !in gw.calls)
    }

    // ---- 3. PIN 1 abgelehnt, PIN 2 klappt ----
    @Test
    fun firstPinRefusedSecondWorks() {
        val gw = FakeGateway(bondWaits = ArrayDeque(listOf(BondWait.NONE, BondWait.BONDED)))
        val log = mutableListOf<String>()
        val out = drive(gw, log)
        val s = assertIs<PairOutcome.Success>(out)
        assertEquals("0000", s.pin)
        assertEquals(listOf("offerPin:1234", "offerPin:0000"), gw.calls.filter { it.startsWith("offerPin") })
        assertTrue(log.any { it.contains("nächste PIN wird versucht") })
    }

    // ---- 4. Alle PINs falsch: eigene Meldung mit allen versuchten ----
    @Test
    fun allPinsWrongEndsInOwnMessage() {
        // Auch der Versuch ohne Bondung scheitert (3 Wege) – sonst wäre es ein Erfolg.
        val gw = FakeGateway(bondWaits = ArrayDeque(listOf(BondWait.NONE, BondWait.NONE, BondWait.NONE)), connResults = connFails(3))
        val out = drive(gw, mutableListOf(), attempts = 1)
        val f = assertIs<PairOutcome.Failure>(out)
        assertEquals(PairFailReason.PIN_ALL_WRONG, f.reason, "Kopplungs-Ursache bleibt erhalten (UI bietet eigene PIN an)")
        assertEquals(PairState.PAIR, f.state)
        assertEquals(listOf("1234", "0000", "6789"), f.triedPins)
        assertEquals(3, f.triedPaths.size, "Alle Wege ohne Bondung wurden versucht")
        assertTrue(f.detail.contains("1234") && f.detail.contains("6789"), "Alle versuchten PINs im Detail")
        assertTrue(f.detail.contains("ohne Bondung"), "Detail nennt auch den Versuch ohne Bondung")
    }

    // ---- 5. Suche läuft noch: cancelDiscovery VOR createBond ----
    @Test
    fun discoveryIsCancelledBeforeBonding() {
        val gw = FakeGateway(discovering = true)
        val out = drive(gw, mutableListOf())
        assertIs<PairOutcome.Success>(out)
        val cancel = gw.calls.indexOf("cancelDiscovery")
        val bond = gw.calls.indexOf("createBond")
        assertTrue(cancel >= 0 && bond >= 0 && cancel < bond, "Suche muss vor dem Koppeln beendet sein: ${gw.calls}")
    }

    // ---- 6. Kopplung-Timeout: Aufräumen + eigene Meldung ----
    @Test
    fun bondTimeoutCleansUpAndReports() {
        val gw = FakeGateway(bondWaits = ArrayDeque(listOf(BondWait.TIMEOUT)), connResults = connFails(3))
        val log = mutableListOf<String>()
        val out = drive(gw, log, attempts = 1)
        val f = assertIs<PairOutcome.Failure>(out)
        assertEquals(PairFailReason.PAIR_TIMEOUT, f.reason)
        assertTrue("removeBond" in gw.calls, "Unklaren Eintrag muss der Automat entfernen")
        assertTrue(log.any { it.contains("Zeitrahmen") })
    }

    // ---- 7. Bond hängt: wird entfernt, nächste PIN ----
    @Test
    fun stuckBondIsRemovedAndReported() {
        val gw = FakeGateway(bondWaits = ArrayDeque(listOf(BondWait.STUCK, BondWait.STUCK, BondWait.STUCK)), connResults = connFails(3))
        val out = drive(gw, mutableListOf(), attempts = 1)
        val f = assertIs<PairOutcome.Failure>(out)
        assertEquals(PairFailReason.BOND_STUCK, f.reason)
        assertEquals(3, gw.calls.count { it == "removeBond" }, "Jeder hängende Eintrag wird entfernt")
    }

    // ---- 8. Socket-Weg 1 scheitert, Weg 2 klappt: Fallback + Gedächtnis ----
    @Test
    fun firstSocketPathFailsSecondWorks() {
        val gw = FakeGateway(connResults = ArrayDeque(listOf(
            ConnResult(false, 3, "connect failed: ECONNREFUSED"),
            ConnResult(true, 9, null),
        )))
        val log = mutableListOf<String>()
        val out = drive(gw, log)
        val s = assertIs<PairOutcome.Success>(out)
        assertEquals(ConnectPath.INSECURE, s.path)
        assertTrue(gw.calls.any { it.startsWith("remember:") }, "Der funktionierende Weg muss gespeichert werden")
        assertTrue(log.any { it.contains("ECONNREFUSED") }, "Jeder Fehler muss im Log stehen – nichts verschluckt")
        assertEquals(2, gw.calls.count { it.startsWith("connect:") })
    }

    // ---- 9. Adapter antwortet mit Müll: keine ELM327-Erkennung ----
    @Test
    fun adapterAnswersGarbageIsNotElm327() {
        val gw = FakeGateway(verify = VerifyResult(true, "??? v9.9", 2))
        val out = drive(gw, mutableListOf(), attempts = 1)
        val f = assertIs<PairOutcome.Failure>(out)
        assertEquals(PairFailReason.NOT_ELM327, f.reason)
        assertEquals(1, gw.calls.count { it.startsWith("connect:") }, "Nach NOT_ELM327 wird nicht wiederholt")
    }

    // ---- 10. Adapter schweigt: „Zündung an?“ ----
    @Test
    fun silentAdapterPointsToIgnition() {
        val gw = FakeGateway(verify = VerifyResult(true, null, 2))
        val log = mutableListOf<String>()
        val out = drive(gw, log, attempts = 1)
        val f = assertIs<PairOutcome.Failure>(out)
        assertEquals(PairFailReason.NO_RESPONSE, f.reason)
        assertTrue(log.any { it.contains("Zündung") })
    }

    // ---- 11. Gerät verschwindet bei der Auswahl ----
    @Test
    fun deviceGoneAtSelectAborts() {
        val gw = FakeGateway(device = null)
        val out = drive(gw, mutableListOf())
        val f = assertIs<PairOutcome.Failure>(out)
        assertEquals(PairFailReason.DEVICE_GONE, f.reason)
        assertEquals(PairState.SELECT, f.state)
        assertTrue("createBond" !in gw.calls)
    }

    // ---- 12. Gerät verschwindet mitten im Verbinden ----
    @Test
    fun deviceGoneWhileConnectingAborts() {
        val gw = FakeGateway(connResults = ArrayDeque(listOf(ConnResult(false, 1, "IO error", gone = true))))
        val log = mutableListOf<String>()
        val out = drive(gw, log)
        val f = assertIs<PairOutcome.Failure>(out)
        assertEquals(PairFailReason.DEVICE_GONE, f.reason)
        assertEquals(PairState.CONNECT, f.state)
        assertTrue(log.any { it.contains("nicht mehr erreichbar") })
    }

    // ---- 13. Gedächtnis: gespeicherter PIN und Weg kommen zuerst ----
    @Test
    fun rememberedPinAndPathComeFirst() {
        val gw = FakeGateway(rememberedPin = "0000", rememberedPath = ConnectPath.CHANNEL1)
        val out = drive(gw, mutableListOf())
        val s = assertIs<PairOutcome.Success>(out)
        assertEquals("0000", s.pin)
        assertEquals(ConnectPath.CHANNEL1, s.path)
        assertEquals("offerPin:0000", gw.calls.firstOrNull { it.startsWith("offerPin") })
        assertEquals("connect:chan1", gw.calls.firstOrNull { it.startsWith("connect:") })
    }

    // ---- 14. Wiederholung mit wachsendem Backoff: zwei Fehlzyklen, dann Erfolg ----
    @Test
    fun retriesWithGrowingWaitThenSucceeds() {
        val gw = FakeGateway(bondWaits = ArrayDeque(listOf(
            BondWait.STUCK, BondWait.NONE, BondWait.NONE, // Versuch 1: alle Pins durch
            BondWait.NONE, BondWait.NONE, BondWait.NONE,  // Versuch 2: alle Pins abgelehnt
            BondWait.BONDED,                             // Versuch 3: gekoppelt
        )), connResults = ArrayDeque(connFails(6) + ConnResult(true, 7, null))) // Versuch 1+2 auch ohne Bondung erfolglos
        val sleeps = mutableListOf<Long>()
        val flow = ObdPairFlow(gw, {}, attempts = 3, sleep = { sleeps += it })
        val out = flow.run(ADDR)
        assertIs<PairOutcome.Success>(out)
        assertEquals(listOf(1000L, 2000L), sleeps, "Backoff muss zwischen den Versuchen wachsen (1s, 2s)")
    }

    // ---- 15. Eigene PIN des Nutzers steht vorn ----
    @Test
    fun customPinGoesFirst() {
        val gw = FakeGateway()
        val flow = ObdPairFlow(gw, {}, sleep = {})
        val out = flow.runWithPin(ADDR, "4321")
        val s = assertIs<PairOutcome.Success>(out)
        assertEquals("4321", s.pin)
        assertEquals("offerPin:4321", gw.calls.firstOrNull { it.startsWith("offerPin") })
    }

    // ---- 16. Adapter lehnt Pairing ab, nimmt aber SPP ohne Bond an (wie bei Car Scanner) ----
    @Test
    fun connectsWithoutBondWhenAdapterRefusesPairing() {
        val gw = FakeGateway(
            bondWaits = ArrayDeque(listOf(BondWait.NONE, BondWait.NONE, BondWait.NONE)),
            connResults = ArrayDeque(listOf(ConnResult(false, 4, "read failed, socket might closed or timeout, read ret: -1"), ConnResult(true, 8, null))),
        )
        val log = mutableListOf<String>()
        val out = drive(gw, log)
        val s = assertIs<PairOutcome.Success>(out)
        assertEquals(ConnectPath.INSECURE, s.path)
        assertEquals(ObdPairFlow.NO_PIN, s.pin)
        assertEquals("ELM327 v1.5", s.adapterSays)
        assertTrue("remember:?/spp-insecure" in gw.calls, "Gedächtnis: Adapter ohne Pairing: ${gw.calls}")
        assertTrue(log.any { it.contains("ohne Bondung") })
        assertEquals(1, log.count { it.startsWith("Versuch ") }, "Erfolg schon im ersten Versuch, kein Backoff")
    }

    // ---- 17. Gedächtnis „ohne Pairing“: PIN-Runde wird übersprungen, gespeicherte PIN '?' nie angeboten ----
    @Test
    fun noBondMemorySkipsPairingNextRun() {
        val gw = FakeGateway(rememberedPin = "?", rememberedPath = ConnectPath.INSECURE)
        val out = drive(gw, mutableListOf())
        val s = assertIs<PairOutcome.Success>(out)
        assertEquals(ConnectPath.INSECURE, s.path)
        assertTrue(gw.calls.none { it == "createBond" || it.startsWith("offerPin") }, "Keine Kopplung: ${gw.calls}")
        assertEquals("connect:spp-insecure", gw.calls.firstOrNull { it.startsWith("connect:") })
    }

    // ---- 18. Gedächtnis „ohne Pairing“ veraltet: Versuch 2 koppelt wieder normal, ohne PIN '?' ----
    @Test
    fun staleNoBondMemoryFallsBackToPairing() {
        val gw = FakeGateway(rememberedPin = "?", connResults = connFails(3))
        val out = drive(gw, mutableListOf())
        val s = assertIs<PairOutcome.Success>(out)
        assertEquals("1234", s.pin)
        assertEquals("offerPin:1234", gw.calls.firstOrNull { it.startsWith("offerPin") })
        assertTrue(gw.calls.none { it == "offerPin:?" })
    }
}

private fun connFails(n: Int) = ArrayDeque(List(n) { ConnResult(false, 3, "connect failed: ECONNREFUSED") })
