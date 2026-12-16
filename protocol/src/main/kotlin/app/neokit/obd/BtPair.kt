package app.neokit.obd

/**
 * Kopplungs-Zustandsautomat für klassische Bluetooth-ELM327-Adapter.
 *
 * Hintergrund: Der Adapter erscheint in der Suche, aber die Kopplung schlägt
 * fehl (Paul, Radio + K30). Die alten Wege nutzten nur den System-PIN-Dialog
 * und einen einzelnen SPP-Socket – bei ELM327-Klone („wrong code“ aus dem SSP-
 * Stack) und bei ROMs ohne Kopplungsdialog läuft das blind in den Timeout.
 *
 * Der Automat ist absichtlich plattformfrei (Modul `:protocol`), damit er mit
 * einem Gefälschten Gateway ohne Android-Gerät getestet werden kann. Die
 * Android-Seite liefert nur die Gateway-Implementierung. Reihenfolge (Pflicht
 * aus dem Auftrag):
 *   Berechtigungen prüfen > Suche beenden > Auswahl > Koppeln mit PIN-Strategie
 *   > Verbinden mit Fallback-Wegen > Adapter prüfen > Fertig.
 * Gedächtnis: Der einmal funktionierende Weg (PIN + Socket-Methode) wird pro
 * Adapter gespeichert und beim nächsten Mal zuerst probiert.
 */

/** Bond-Zustand eines Geräts, abstrahiert von den Android-Konstanten. */
enum class BondState { NONE, BONDING, BONDED, UNKNOWN }

/**
 * Die drei bekannten Wege zum SPP-Socket. Reihenfolge = Versuchsreihenfolge,
 * falls nichts gespeichert ist. `CHANNEL1` ist der Reflexions-Trick auf die
 * verdeckte Methode und muss vom Gateway per Reflection aufgelöst werden;
 * fehlt die Methode zur Laufzeit, antwortet das Gateway `ok=false` (statt zu
 * werfen) – dann läuft der nächste Weg.
 */
enum class ConnectPath(val id: String, val label: String) {
    SECURE("spp", "Sicherer SPP-Socket"),
    INSECURE("spp-insecure", "Unsicherer SPP-Socket"),
    CHANNEL1("chan1", "Socket auf festem Kanal 1 (Reflexion)");

    companion object {
        fun fromId(id: String): ConnectPath? = entries.firstOrNull { it.id == id }
    }
}

/** Fehlerursachen mit deutschem Text und nächster Handlung – keine Sammelmeldung. */
enum class PairFailReason(val de: String, val en: String, val nextAction: String) {
    NO_PERMISSIONS(
        "Bluetooth-Berechtigung fehlt. Der NeoKit-Berechtigungsdialog wurde evtl. vom Radio blockiert; die Berechtigung lässt sich in den Android-Einstellungen unter Apps > NeoKit > Berechtigungen setzen.",
        "Bluetooth permission missing. Set it under Settings > Apps > NeoKit > Permissions.",
        "Berechtigung in den App-Einstellungen setzen und erneut versuchen"),
    BT_OFF(
        "Bluetooth ist aus. Der Adapter kann nur gefunden und gekoppelt werden, wenn Bluetooth aktiv ist.",
        "Bluetooth is off.",
        "Bluetooth einschalten und erneut versuchen"),
    DEVICE_GONE(
        "Der Adapter ist nicht mehr erreichbar – er ist womöglich ausgezogen oder der Bluetooth-Controller wurde neu gestartet.",
        "The adapter is no longer reachable.",
        "Adapter einstecken bzw. wieder einschalten und neu suchen"),
    PAIR_REFUSED(
        "Die Kopplung wurde abgelehnt, bevor eine PIN gesetzt werden konnte. Der Adapter antwortet nicht auf die Koppelanfrage.",
        "Pairing was refused before a PIN could be offered.",
        "Alte Kopplung löschen und erneut versuchen"),
    PIN_ALL_WRONG(
        "Alle bekannten PINs (1234, 0000, 6789) wurden abgelehnt. Der Adapter verlangt womöglich eine andere PIN.",
        "All known PINs were refused; the adapter may want a different one.",
        "Eigene PIN eingeben und erneut koppeln"),
    PAIR_TIMEOUT(
        "Die Kopplung hat den Zeitrahmen erreicht, ohne abgeschlossen zu werden.",
        "Pairing timed out.",
        "Alte Kopplung löschen und erneut versuchen"),
    BOND_STUCK(
        "Der Kopplungseintrag hängt (Zustand „koppelt“). Der hängende Eintrag wurde entfernt – bitte neu koppeln.",
        "The bond entry was stuck and has been removed; please pair again.",
        "Erneut koppeln"),
    CONNECT_FAILED(
        "Der Socket zum Adapter ließ sich auf keinem der drei Wege öffnen.",
        "No socket path to the adapter could be opened.",
        "Zündung an? Adapter neu einstecken, dann „Alte Kopplung löschen“ und erneut versuchen"),
    NO_RESPONSE(
        "Der Adapter hat auf den Reset-Befehl (ATZ) nicht geantwortet. Häufigste Ursache: die Zündung ist aus.",
        "The adapter did not answer the reset command. Ignition is usually the cause.",
        "Zündung an und erneut versuchen"),
    NOT_ELM327(
        "Der Adapter antwortet, aber die Antwort enthält keine ELM327-Kennung. Eventuell ist das kein OBD2-Adapter oder die Firmware ist spezial.",
        "The adapter answered, but not like an ELM327.",
        "Prüfen, ob es ein ELM327-Klon ist"),
    ADAPTER_BUSY(
        "Der Adapter ist belegt – evtl. nutzt noch eine andere App den SPP-Kanal.",
        "The adapter is busy, likely still used by another app.",
        "Andere Apps schließen und erneut versuchen");
}

/** Ein Gerät aus der Suche oder den gekoppelten Listen. */
data class PairDevice(
    val address: String,
    val name: String,
    val bonded: Boolean,
    val majorClass: Int?, // Bluetooth-Geräteklasse (major device class), null wenn unbekannt
)

/** Ergebnis von `waitBond`: wie endete der Versuch, den Bond abzuwarten? */
enum class BondWait { BONDED, NONE, TIMEOUT, STUCK }

/** Ergebnis eines Socket-Versuchs. `gone=true` heißt: Gerät nicht mehr da. */
data class ConnResult(val ok: Boolean, val ms: Long, val error: String?, val gone: Boolean = false)

/** Ergebnis der Adapterprüfung (ATZ-Antwort). `text=null` heißt: keine Antwort. */
data class VerifyResult(val opened: Boolean, val text: String?, val ms: Long)

/**
 * Was die App von der Plattform braucht. Die Android-Implementierung
 * (`BtPairAndroid`) nutzt die öffentlichen Bluetooth-APIs plus zwei verdeckte
 * Methoden per Reflection (`removeBond`, `createRfcommSocket(int)`); fehlt eine,
 * antwortet das Gateway sauber und loggt es, statt zu werfen.
 */
interface BtPairGateway {
    /** Fehlende Runtime-Berechtigungen (leer = alle da), nur die für Suche und Koppeln nötigen. */
    fun missingPermissions(): List<String>

    fun bluetoothOn(): Boolean

    /** Standort ein/aus – vor Android 12 Pflicht für die Suche, danach optional. */
    fun locationOn(): Boolean

    /** Läuft gerade eine Gerätesuche? (dann muss sie vor dem Koppeln beendet werden) */
    fun discovering(): Boolean

    fun cancelDiscovery()

    /** Alle sichtbaren/gekoppelten Adapter; Name darf ohne Permission throwen → Gateway fängt ab. */
    fun devices(): List<PairDevice>

    fun bondState(address: String): BondState

    /** `true` = die Anfrage wurde gestellt (nicht ob sie succeeded). */
    fun createBond(address: String): Boolean

    /** Übermittelt dem Stack den nächsten PIN-Kandidaten. `false` = Stack nimmt keine PIN an (nur System-Dialog möglich). */
    fun offerPin(address: String, pin: String): Boolean

    /**
     * Wartet auf Bond-Veränderungen bis `timeoutMs`. `STUCK` kommt zurück, wenn der
     * Zustand `BONDING` nach `stuckMs` nicht endet (Auftrag: hängenden Zustand
     * erkennen und aufräumen).
     */
    fun waitBond(address: String, timeoutMs: Long, stuckMs: Long): BondWait

    /** Entfernt einen (auch hängenden) Kopplungseintrag kontrolliert. */
    fun removeBond(address: String): Boolean

    fun connect(address: String, path: ConnectPath, timeoutMs: Long): ConnResult

    /** Prüft den Adapter: Öffnen + „ATZ\r“ + Antwort bis Prompt lesen. */
    fun verify(address: String): VerifyResult

    /** Gespeicherter Weg des Adapters (null, wenn nie erfolgreich). */
    fun recall(address: String): Pair<String?, ConnectPath?>

    /** Speichert den funktionierenden Weg als Gedächtnis für das nächste Mal. */
    fun remember(address: String, pin: String, path: ConnectPath)
}

/** Die Schritte des Automaten – auch für den Status-Bildschirm nutzbar. */
enum class PairState {
    IDLE, PERMISSIONS, DISCOVERY, SELECT, PAIR, BOND_WAIT, CONNECT, VERIFY, DONE, FAILED;

    /** Deutscher Klartext-Status für die UI (und den Log). */
    fun label(): String = when (this) {
        IDLE -> "Bereit"
        PERMISSIONS -> "Prüfe Berechtigungen …"
        DISCOVERY -> "Beende laufende Suche …"
        SELECT -> "Wähle Adapter aus …"
        PAIR -> "Koppeln mit PIN-Strategie …"
        BOND_WAIT -> "Warte auf Kopplung …"
        CONNECT -> "Verbinde mit dem Adapter …"
        VERIFY -> "Prüfe, ob der Adapter ein ELM327 ist …"
        DONE -> "Adapter gekoppelt und verbunden"
        FAILED -> "Kopplung fehlgeschlagen"
    }
}

/** Das Ergebnis eines kompletten Laufs – UI-fähig (Klartext + was versucht wurde). */
sealed class PairOutcome {
    data class Success(
        val address: String,
        val name: String,
        val pin: String,
        val path: ConnectPath,
        val connectMs: Long,
        val adapterSays: String,
    ) : PairOutcome()

    data class Failure(
        val state: PairState,
        val reason: PairFailReason,
        val detail: String,
        val triedPins: List<String>,
        val triedPaths: List<ConnectPath>,
    ) : PairOutcome()
}

/**
 * Der Zustandsautomat. Läuft auf einem Hintergrund-Thread ( blockiert den
 * UI-Thread nicht; alle Gateway-Aufrufe sind dort erlaubt). `log` bekommt jede
 * Entscheidung und die vollständigen Fehler-Texte der Plattform – nichts wird
 * verschluckt.
 */
class ObdPairFlow(
    private val gw: BtPairGateway,
    private val log: (String) -> Unit = {},
    private val onState: (PairState) -> Unit = {},
    private val pins: List<String> = listOf("1234", "0000", "6789"),
    private val attempts: Int = 3,
    private val pairTimeoutMs: Long = 30_000,
    private val bondStuckMs: Long = 10_000,
    private val connectTimeoutMs: Long = 12_000,
    private val sleep: (Long) -> Unit = { ms -> if (ms > 0) try { Thread.sleep(ms) } catch (_: InterruptedException) {} },
) {
    @Volatile var state: PairState = PairState.IDLE
        private set

    /** Das Ergebnis des letzten Laufs – für den Status-Bildschirm. */
    @Volatile var lastOutcome: PairOutcome? = null
        private set

    /**
     * Kompletter Lauf. `forcedPin` (Nutzer-eigene PIN nach „alle PINs falsch“)
     * steht vorn in der PIN-Reihenfolge. Bei Fehlern im Kopplungs-/Verbind-Teil
     * wird ein hängender Eintrag entfernt und bis `attempts` Mal wiederholt;
     * der einmal funktionierende Weg (Gedächtnis) wird beim nächsten Aufruf
     * zuerst probiert.
     */
    fun run(address: String, name: String = "?", forcedPin: String? = null): PairOutcome {
        go(PairState.PERMISSIONS)
        val missing = gw.missingPermissions()
        if (missing.isNotEmpty()) {
            log("Berechtigung fehlt: ${missing.joinToString()} – Abbruch, kein Koppelversuch gestartet")
            return fail(PairState.PERMISSIONS, PairFailReason.NO_PERMISSIONS, "Fehlend: ${missing.joinToString()}", emptyList(), emptyList())
        }
        if (!gw.bluetoothOn()) {
            log("Bluetooth ist aus – Abbruch")
            return fail(PairState.PERMISSIONS, PairFailReason.BT_OFF, "Bluetooth-Adapter ist nicht eingeschaltet", emptyList(), emptyList())
        }
        if (!gw.locationOn()) {
            // Vor Android 12 findet die Suche ohne Standort nicht; ab 12 ist es nur noch
            // für die alte Suche hilfreich – wir brechen nicht ab, nur ein Log-Hinweis.
            log("Standort ist aus – bei Android <= 12 findet die Suche sonst keine Geräte (nur Hinweis)")
        }

        go(PairState.DISCOVERY)
        // Pflicht: cancelDiscovery() VOR createBond() und vor JEDEM Verbindungsaufbau.
        if (gw.discovering()) {
            log("Laufende Suche aktiv – cancelDiscovery() vor dem Koppeln")
            gw.cancelDiscovery()
        } else {
            log("Keine laufende Suche – nichts zu beenden")
        }

        go(PairState.SELECT)
        val (rememberedPin, rememberedPath) = gw.recall(address)
        val device = gw.devices().firstOrNull { it.address == address }
        if (device == null && gw.bondState(address) != BondState.BONDED) {
            log("Gerät $address ist weder gekoppelt noch in der Liste – evtl. bereits ausgezogen")
            return fail(PairState.SELECT, PairFailReason.DEVICE_GONE, "Gerät nicht auffindbar: $address", emptyList(), emptyList())
        }
        val displayName = device?.name ?: name
        log("Auswahl: $displayName ($address), Bond=${gw.bondState(address)}, Gedächtnis: pin=$rememberedPin weg=${rememberedPath?.id ?: "keins"}")

        // PIN-Reihenfolge mit Gedächtnis + eigener PIN: eigene/gespeicherte PIN steht vorn.
        val pinOrder = buildList {
            if (forcedPin != null) add(forcedPin)
            // "?" heißt im Gedächtnis: Adapter verbindet ohne Pairing – keine echte PIN.
            val realPin = rememberedPin?.takeIf { it.isNotBlank() && it != NO_PIN }
            if (realPin != null && realPin != forcedPin) add(realPin)
            pins.forEach { p -> if (p != forcedPin && p != realPin) add(p) }
        }
        // Socket-Reihenfolge mit Gedächtnis: der gespeicherte Weg zuerst, dann die Defaults.
        val pathOrder = buildList {
            if (rememberedPath != null) add(rememberedPath)
            ConnectPath.entries.forEach { p -> if (p != rememberedPath) add(p) }
        }

        val triedPins = mutableListOf<String>()
        val triedPaths = mutableListOf<ConnectPath>()
        var lastFailure: PairOutcome? = null

        for (attempt in 1..attempts) {
            log("Versuch $attempt/$attempts startet")
            // Nach einem Fehlschlag: hängenden/alten Eintrag kontrolliert entfernen.
            val bond0 = gw.bondState(address)
            if (bond0 == BondState.BONDING && attempt > 1) {
                log("Hängender Kopplungseintrag (BONDING) aus dem letzten Versuch – wird entfernt (removeBond)")
                gw.removeBond(address)
            }

            // ---- KOPPELN mit PIN-Strategie ----
            go(PairState.PAIR)
            var paired = false
            var pairPin: String? = null
            var lastWait = BondWait.NONE
            // Gedächtnis sagt: dieser Adapter verbindet ohne Pairing. Im ersten Versuch
            // die PIN-Runde (bis zu ~30 s) überspringen; scheitert das, koppeln die
            // weiteren Versuche wieder normal.
            val skipPair = attempt == 1 && rememberedPin == NO_PIN && forcedPin == null && bond0 != BondState.BONDED
            if (skipPair) {
                log("Gedächtnis: $address verbindet ohne Pairing – Kopplung übersprungen")
            } else if (bond0 == BondState.BONDED) {
                // Ein alter Bond steht schon – kein createBond nötig, nur den Weg prüfen.
                paired = true
                pairPin = rememberedPin ?: forcedPin ?: NO_PIN
                log("Bereits gekoppelt ($address) – Kopplung übersprungen")
            } else {
                for (pin in pinOrder) {
                    triedPins += pin
                    val started = gw.createBond(address)
                    if (!started) {
                        log("createBond($address) wurde nicht gestartet – Stack lehnt die Anfrage ab")
                        // Ohne gestartete Anfrage kommt kein Bond; nächste PIN, sonst PAIR_REFUSED.
                        lastWait = BondWait.NONE
                        continue
                    }
                    val pinAccepted = gw.offerPin(address, pin)
                    log("PIN '$pin' übergeben: ${if (pinAccepted) "vom Stack angenommen" else "nicht möglich – nur System-Dialog"}")

                    go(PairState.BOND_WAIT)
                    lastWait = gw.waitBond(address, pairTimeoutMs, bondStuckMs)
                    when (lastWait) {
                        BondWait.BONDED -> {
                            paired = true
                            pairPin = pin
                            log("Bond steht: $address ist gekoppelt (PIN '$pin')")
                            break
                        }
                        BondWait.NONE -> {
                            log("PIN '$pin' abgelehnt – nächste PIN wird versucht")
                        }
                        BondWait.STUCK -> {
                            log("Bond hängt (BONDING über ${bondStuckMs} ms) – Eintrag wird entfernt, nächste PIN")
                            gw.removeBond(address)
                        }
                        BondWait.TIMEOUT -> {
                            log("Kopplung erreichte den Zeitrahmen ($pairTimeoutMs ms) ohne Abschluss – Eintrag wird entfernt")
                            gw.removeBond(address)
                            break // Der Stack-Zustand ist unklar; neue Runde mit Backoff.
                        }
                    }
                }
            }

            // Viele ELM327-Klone nehmen SPP-Verbindungen auch ohne Bond an (so verbinden
            // Apps wie Car Scanner). Scheitert die Kopplung, wird deshalb trotzdem
            // verbunden; die Kopplungs-Ursache bleibt erhalten, falls auch das scheitert.
            var pairReason: PairFailReason? = null
            if (!paired && !skipPair) {
                pairReason = when {
                    lastWait == BondWait.TIMEOUT && triedPins.size == 1 -> PairFailReason.PAIR_TIMEOUT
                    lastWait == BondWait.STUCK -> PairFailReason.BOND_STUCK
                    else -> PairFailReason.PIN_ALL_WRONG
                }
                log("Kopplung fehlgeschlagen (${pairReason.de}) – Verbindung ohne Bondung wird versucht")
            }

            // ---- VERBINDEN mit Fallback-Wegen ----
            go(PairState.CONNECT)
            var connOk = false
            var connMs = 0L
            var usedPath: ConnectPath? = null
            for (path in pathOrder) {
                triedPaths += path
                // Pflicht: Suche beenden VOR jedem Verbindungsaufbau.
                if (gw.discovering()) {
                    log("Suche läuft – wird vor dem Verbinden beendet")
                    gw.cancelDiscovery()
                }
                val res = gw.connect(address, path, connectTimeoutMs)
                log("Verbindungsversuch ${path.label}: ok=${res.ok}, ${res.ms} ms, Fehler=${res.error ?: "–"}")
                if (res.gone) {
                    log("Gerät während des Verbindens nicht mehr erreichbar – Abbruch")
                    return fail(PairState.CONNECT, PairFailReason.DEVICE_GONE, "Verbindungsfehler: ${res.error ?: "Gerät verschwunden"}", triedPins.toList(), triedPaths.toList())
                }
                if (res.ok) {
                    connOk = true
                    connMs = res.ms
                    usedPath = path
                    log("Verbindung erfolgreich über ${path.label} (${res.ms} ms)")
                    break
                }
            }
            if (!connOk || usedPath == null) {
                val ways = triedPaths.map { it.id }.joinToString()
                lastFailure = if (pairReason != null) {
                    // Kopplungs-Ursache behalten: die UI bietet bei PIN_ALL_WRONG „Eigene PIN“ an.
                    fail(PairState.PAIR, pairReason, "Keine PIN hat den Bond hergestellt; versucht: ${triedPins.joinToString()}. Verbindung ohne Bondung scheiterte ebenfalls (Wege: $ways)", triedPins.toList(), triedPaths.toList())
                } else {
                    fail(PairState.CONNECT, PairFailReason.CONNECT_FAILED, "Alle Wege fehlgeschlagen: $ways", triedPins.toList(), triedPaths.toList())
                }
                log("Verbindung fehlgeschlagen auf allen Wegen – nächster Versuch mit ev. anderem Weg")
                val backoff = (1000L shl (attempt - 1)).coerceAtMost(8_000)
                log("Warte ${backoff} ms vor dem nächsten Versuch")
                sleep(backoff)
                continue
            }

            // ---- ADAPTER PRÜFEN (ATZ-Antwort muss einen ELM327 erkennen lassen) ----
            go(PairState.VERIFY)
            val ver = gw.verify(address)
            log("Adapterprüfung: opened=${ver.opened}, Antwort='${ver.text ?: "(keine)"}', ${ver.ms} ms")
            if (!ver.opened || ver.text == null) {
                lastFailure = fail(PairState.VERIFY, PairFailReason.NO_RESPONSE, "ATZ ohne Antwort – Zündung an? " + (if (paired) "Bond steht aber." else "Verbindung ohne Bondung stand aber."), triedPins.toList(), triedPaths.toList())
                log("Adapter antwortet nicht (Zündung an?) – nächster Versuch")
                val backoff = (1000L shl (attempt - 1)).coerceAtMost(8_000)
                sleep(backoff)
                continue
            }
            if (!ver.text.contains("ELM", ignoreCase = true)) {
                lastFailure = fail(PairState.VERIFY, PairFailReason.NOT_ELM327, "Antwort ohne ELM-Kennung: ${ver.text.take(80)}", triedPins.toList(), triedPaths.toList())
                log("Adapter ist kein erkannter ELM327 – Abbruch, Wiederholung nicht sinnvoll")
                return lastFailure
            }

            // ---- FERTIG: Gedächtnis speichern, damit der nächste Mal denselben Weg zuerst nimmt ----
            val pinUsed = pairPin ?: NO_PIN
            if (!paired) log("Verbunden ohne Bondung – dieser Adapter braucht kein Pairing")
            gw.remember(address, pinUsed, usedPath)
            log("Gedächtnis gespeichert für $address: pin=$pinUsed weg=${usedPath.id}")
            go(PairState.DONE)
            val success = PairOutcome.Success(address, displayName, pinUsed, usedPath, connMs, ver.text)
            lastOutcome = success
            log("Fertig: $displayName gekoppelt und verbunden – Adapter sagt: ${ver.text}")
            return success
        }

        // Alle Versuche ausgeschöpft – letzten Fehler zurückgeben.
        lastOutcome = lastFailure
        return lastFailure ?: fail(PairState.PAIR, PairFailReason.PIN_ALL_WRONG, "Kein Erfolg nach $attempts Versuchen", triedPins.toList(), triedPaths.toList())
    }

    /** Lauf mit einer vom Nutzer eingestellten eigenen PIN (nach „alle PINs falsch“). */
    fun runWithPin(address: String, pin: String, name: String = "?"): PairOutcome {
        log("Lauf mit eigener PIN '$pin'")
        return run(address, name, pin)
    }

    companion object {
        /** PIN-Platzhalter: verbunden ohne eigene Kopplung (ohne Bond oder mit altem Bond). */
        const val NO_PIN = "?"
    }

    /** Zustandswechsel mit Meldung – der Status-Bildschirm hängt hier live dran. */
    private fun go(s: PairState) {
        state = s
        onState(s)
    }

    private fun fail(
        state: PairState,
        reason: PairFailReason,
        detail: String,
        triedPins: List<String>,
        triedPaths: List<ConnectPath>,
    ): PairOutcome {
        go(state) // dieser Lauf ist durch: den letzten Zustand melden
        val o = PairOutcome.Failure(state, reason, detail, triedPins, triedPaths)
        lastOutcome = o
        return o
    }
}