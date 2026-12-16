package app.neokit.core

import app.neokit.obd.PairOutcome
import app.neokit.obd.PairState

/**
 * Der letzte Kopplungs-Lauf für den Status-Bildschirm (Einstellungen › OBD2)
 * und den Log-Export: Zustand, Fehlerursache, letzter Erfolg. Keine
 * Fahrzeugdaten und kein Standort – nur was Paul zum Fehen brauchen kann.
 */
object PairStatus {
    @Volatile var stateLabel = "Bereit"
    @Volatile var detail = ""
    @Volatile var lastSuccess = ""
    @Volatile var lastFailure = ""

    /** Live-Zustand während eines Laufs (aus dem ObdPairFlow). */
    fun setState(s: PairState) { stateLabel = s.label() }

    fun update(o: PairOutcome) {
        when (o) {
            is PairOutcome.Success -> {
                stateLabel = "Fertig"; detail = ""
                lastSuccess = "${o.name} ${o.address} · ${if (o.pin == app.neokit.obd.ObdPairFlow.NO_PIN) "ohne eigene Kopplung" else "PIN " + o.pin} · Weg ${o.path.label} · Verbindung ${o.connectMs} ms"
                lastFailure = ""
                AppLog.i("obdpair", "Status: erfolgreich – $lastSuccess")
            }
            is PairOutcome.Failure -> {
                stateLabel = o.state.label(); detail = "${o.reason.de} (${o.detail})"
                lastFailure = detail
                AppLog.w("obdpair", "Status: fehlgeschlagen bei ${o.state.label()} – ${o.reason.de} (${o.detail})")
            }
        }
    }

    /** Nach „Alte Kopplung löschen“: alter Fehler ist Geschichte. */
    fun reset() { stateLabel = "Bereit"; detail = ""; lastFailure = "" }

    /** Für den Export (Abschnitt „== OBD-Kopplung ==“): kompakt, ohne Fahrzeugdaten. */
    fun report(): String = buildString {
        append("Zustand: $stateLabel\n")
        if (detail.isNotEmpty()) append("Letzter Fehler: $detail\n")
        if (lastSuccess.isNotEmpty()) append("Letzter Erfolg: $lastSuccess\n")
        val lines = AppLog.lines().filter { it.contains("obdpair") }.takeLast(80)
        if (lines.isNotEmpty()) {
            append("Kopplungs-Log (die letzten ${lines.size} Einträge):\n")
            lines.forEach { append(it).append('\n') }
        }
    }
}
