package app.neokit.core

import app.neokit.obd.PairDevice

/**
 * Was die Suche in der App gerade gesehen hat (Name, Klasse, Bond-Zustand).
 * Die Gateway-Liste damit ergänzt Adapter, die noch nicht gekoppelt sind –
 * sonst wüsste der Kopplungs-Automat beim Auswählen nur die MAC.
 */
object PairRegistry {
    private val seen = java.util.concurrent.ConcurrentHashMap<String, PairDevice>()

    fun note(address: String, name: String, majorClass: Int?) {
        val old = seen[address]
        seen[address] = PairDevice(address, name.ifEmpty { old?.name ?: "" }, false, majorClass ?: old?.majorClass)
    }

    fun known(): List<PairDevice> = seen.values.toList()

    fun forget(address: String) { seen.remove(address) }
}
