package app.neokit.handy

import android.content.Context
import app.neokit.bridge.SecretStore
import java.util.UUID

/** Settings of the phone app; the shared bridge secret is kept separately and encrypted with an Android-Keystore key. */
class Prefs(ctx: Context) : SecretStore {
    private val p = ctx.getSharedPreferences("handy", Context.MODE_PRIVATE)
    private val s = ctx.getSharedPreferences("bridge_secrets", Context.MODE_PRIVATE)

    val myId: String
        get() = p.getString("id", null) ?: UUID.randomUUID().toString().also { p.edit().putString("id", it).apply() }

    var enabled: Boolean get() = p.getBoolean("enabled", true); set(v) { p.edit().putBoolean("enabled", v).apply() }
    var radioAddress: String get() = p.getString("radio", "") ?: ""; set(v) { p.edit().putString("radio", v).apply() }
    var radioName: String get() = p.getString("radioName", "") ?: ""; set(v) { p.edit().putString("radioName", v).apply() }
    var weather: Boolean get() = p.getBoolean("weather", true); set(v) { p.edit().putBoolean("weather", v).apply() }
    /** Share the phone's internet with the radio over the bridge (uses mobile data). */
    var shareNet: Boolean get() = p.getBoolean("shareNet", false); set(v) { p.edit().putBoolean("shareNet", v).apply() }
    var phoneLocation: Boolean get() = p.getBoolean("phoneLoc", false); set(v) { p.edit().putBoolean("phoneLoc", v).apply() }
    var associationId: Int get() = p.getInt("assoc", -1); set(v) { p.edit().putInt("assoc", v).apply() }
    /** Last sent weather as JSON (re-sent after a reconnect if still fresh). */
    var lastWeather: String get() = p.getString("lastWeather", "") ?: ""; set(v) { p.edit().putString("lastWeather", v).apply() }

    override fun secret(peer: String): ByteArray? = s.getString(key(peer), null)?.let { KeyBox.open(it) }
    override fun save(peer: String, secret: ByteArray) { s.edit().clear().putString(key(peer), KeyBox.seal(secret)).commit() }
    fun forgetPairing() { s.edit().clear().commit() }
    fun paired() = s.all.isNotEmpty()
    private fun key(peer: String) = "peer_" + peer.hashCode().toUInt().toString(16)
}
