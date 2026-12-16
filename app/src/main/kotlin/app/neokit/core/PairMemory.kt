package app.neokit.core

import app.neokit.obd.ConnectPath

/**
 * Gedächtnis pro Adapter: Der einmal funktionierende Weg (PIN + Socket-Methode)
 * wird gespeichert und beim nächsten Koppeln/Verbinden zuerst probiert – auf
 * jedem Gerät unterschiedlich, weil ELM327-Klone beim SSP-Stack varyen.
 */
object PairMemory {
    private fun key(mac: String) = "obdPair_${mac.uppercase()}"

    /** Gespeicherte PIN und Socket-Weg; null, wenn für diesen Adapter nichts gespeichert ist. */
    fun recall(s: Settings, mac: String): Pair<String?, ConnectPath?> {
        val raw = s.prefs.getString(key(mac), null) ?: return null to null
        val pin = raw.substringAfter("pin=", "").substringBefore(";").ifEmpty { null }
        val path = ConnectPath.fromId(raw.substringAfter("path=", ""))
        return pin to path
    }

    /** `null`-Felder lassen den bisherigen Wert stehen (Weg oder PIN einzeln nachziehbar). */
    fun remember(s: Settings, mac: String, pin: String?, pathId: String?) {
        val (oldPin, oldPath) = recall(s, mac)
        val p = pin ?: oldPin
        val path = pathId ?: oldPath?.id
        s.prefs.edit().putString(key(mac), "pin=${p ?: ""};path=${path ?: ""}").apply()
    }

    /** „Alte Kopplung löschen“: auch das Gedächtnis des Adapters wird verworfen. */
    fun forget(s: Settings, mac: String) { s.prefs.edit().remove(key(mac)).apply() }
}
