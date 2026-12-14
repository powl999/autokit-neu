package app.neokit.bridge

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Stores the shared secret per peer id (radio: per phone, phone: per radio). */
interface SecretStore {
    fun secret(peer: String): ByteArray?
    fun save(peer: String, secret: ByteArray)
}

class MemoryStore : SecretStore {
    val map = HashMap<String, ByteArray>()
    override fun secret(peer: String) = map[peer]
    override fun save(peer: String, secret: ByteArray) { map[peer] = secret }
}

/**
 * Session logic of one bridge connection, independent of the transport (RFCOMM, BLE, test pipe).
 * Radio = [Role.RADIO] (server), phone = [Role.PHONE] (client).
 *
 * Handshake: both send hello with a random nonce. Known peer: the phone proves the stored secret
 * with HMAC-SHA256 over both nonces, the radio answers with its own proof → READY. Unknown peer:
 * the radio shows a 6-digit pairing code; the phone proves it the same way, the radio then sends a
 * new random 32-byte secret (link is already Bluetooth-encrypted) that both store. Wrong proofs end
 * the connection; after 3 wrong codes the radio makes a new code. After READY: heartbeats every
 * [heartbeatMs], connection counts as dead after [timeoutMs] without any message.
 */
class BridgeLink(
    val role: Role,
    private val myId: String,
    private val myName: String,
    private val store: SecretStore,
    private val send: (Msg) -> Unit,
    private val now: () -> Long,
    private val events: Events,
    private val rnd: SecureRandom = SecureRandom(),
    /** Radio: shared across connections, so wrong codes count over reconnects. */
    val pairing: Pairing = Pairing(),
) {
    enum class Role { RADIO, PHONE }
    enum class State { HELLO, PAIRING, AUTH, READY, CLOSED }

    interface Events {
        /** Radio: a pairing code is needed (show it); phone: ask the user for the code shown on the radio. */
        fun needCode(peerName: String) {}
        fun ready(peerId: String, peerName: String) {}
        fun message(m: Msg) {}
        fun closed(reason: String) {}
        fun rtt(ms: Long) {}
    }

    var state = State.HELLO; private set
    var peerId = ""; private set
    var peerName = ""; private set
    var heartbeatMs = 15_000L
    var timeoutMs = 45_000L
    /** Radio: current pairing code (null = pairing not open). Phone: code entered by the user. */
    var code: String?
        get() = pairing.code
        set(v) { pairing.code = v }
    val failedCodes get() = pairing.failures
    var lastRttMs = -1L; private set
    var lastRx = now(); private set
    private var lastTx = 0L
    private val myNonce = ByteArray(16).also { rnd.nextBytes(it) }
    private var peerNonce = ByteArray(0)

    private var helloSent = false

    /** Sends our hello (once); also done automatically when the peer's hello arrives first. */
    fun start() { if (helloSent) return; helloSent = true; lastRx = now(); out(Msg(Bridge.T.HELLO, mapOf("ver" to Bridge.VERSION, "id" to myId, "name" to myName, "nonce" to b64(myNonce)))) }

    private fun out(m: Msg) { lastTx = now(); send(m) }

    fun close(reason: String) {
        if (state == State.CLOSED) return
        state = State.CLOSED
        events.closed(reason)
    }

    /** Called with every received message (null = frame that could not be decoded: dropped). */
    fun receive(m: Msg?) {
        if (state == State.CLOSED) return
        lastRx = now()
        if (m == null) return
        when (m.type) {
            Bridge.T.HELLO -> onHello(m)
            Bridge.T.AUTH -> onAuth(m)
            Bridge.T.PAIR -> onPair(m)
            Bridge.T.PAIR_OK -> onPairOk(m)
            Bridge.T.ERROR -> { if (state != State.READY) close("Gegenstelle: ${m.data.str("msg") ?: "Fehler"}") else events.message(m) }
            Bridge.T.PING -> if (state == State.READY) out(Msg(Bridge.T.PONG, mapOf("sent" to m.data["sent"])))
            Bridge.T.PONG -> if (state == State.READY) (m.data.num("sent")?.toLong())?.let { lastRttMs = now() - it; events.rtt(lastRttMs) }
            Bridge.T.HEARTBEAT -> {}
            else -> if (state == State.READY) events.message(m)   // unknown types too: the app decides, the link ignores
        }
    }

    private fun onHello(m: Msg) {
        if (state != State.HELLO) return
        start()   // our hello must go out before auth/pair (order on the wire)
        val ver = m.data.num("ver")?.toInt() ?: 0
        if (ver != Bridge.VERSION) { reject("Protokollversion $ver statt ${Bridge.VERSION}"); return }
        peerId = m.data.str("id") ?: ""; peerName = m.data.str("name") ?: "?"
        peerNonce = m.data.str("nonce")?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() } ?: ByteArray(0)
        if (peerId.isEmpty() || peerNonce.size != 16) { reject("hello unvollständig"); return }
        val secret = store.secret(peerId)
        if (role == Role.PHONE) {
            if (secret != null) { state = State.AUTH; out(Msg(Bridge.T.AUTH, mapOf("mac" to b64(proof(secret, "P"))))) }
            else { state = State.PAIRING; events.needCode(peerName); code?.let { submitCode(it) } }
        } else {
            state = if (secret != null) State.AUTH else State.PAIRING
            if (state == State.PAIRING) { if (code == null) code = newCode(); events.needCode(peerName) }
        }
    }

    /** Phone: user typed the radio's code. */
    fun submitCode(c: String) {
        code = c
        if (role != Role.PHONE || state != State.PAIRING) return
        out(Msg(Bridge.T.PAIR, mapOf("proof" to b64(proof(c.toByteArray(), "pair")))))
    }

    private fun onPair(m: Msg) {
        if (role != Role.RADIO || state != State.PAIRING) { reject("unerwartete Kopplung"); return }
        val c = code
        val got = m.data.str("proof")?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
        if (c == null || got == null || !MessageDigest.isEqual(got, proof(c.toByteArray(), "pair", peerFirst = true))) {
            pairing.failures++
            if (pairing.failures >= 3) { code = newCode(); pairing.failures = 0 }
            reject("falscher Kopplungs-Code"); return
        }
        val secret = ByteArray(32).also { rnd.nextBytes(it) }
        store.save(peerId, secret)
        out(Msg(Bridge.T.PAIR_OK, mapOf("secret" to b64(secret), "proof" to b64(proof(c.toByteArray(), "ok")))))
        code = null
        becomeReady()
    }

    private fun onPairOk(m: Msg) {
        if (role != Role.PHONE || state != State.PAIRING) return
        val c = code ?: run { reject("kein Code"); return }
        val got = m.data.str("proof")?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
        if (got == null || !MessageDigest.isEqual(got, proof(c.toByteArray(), "ok", peerFirst = true))) { reject("Radio-Bestätigung falsch"); return }
        val secret = m.data.str("secret")?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
        if (secret == null || secret.size != 32) { reject("Geheimnis fehlt"); return }
        store.save(peerId, secret)
        becomeReady()
    }

    private fun onAuth(m: Msg) {
        val secret = store.secret(peerId)
        val got = m.data.str("mac")?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
        if (secret == null || got == null) { reject("nicht gekoppelt"); return }
        if (role == Role.RADIO) {
            if (state != State.AUTH || !MessageDigest.isEqual(got, proof(secret, "P", peerFirst = true))) { reject("Sitzung nicht bestätigt"); return }
            out(Msg(Bridge.T.AUTH, mapOf("mac" to b64(proof(secret, "R")))))
            becomeReady()
        } else {
            if (state != State.AUTH || !MessageDigest.isEqual(got, proof(secret, "R", peerFirst = true))) { reject("Radio nicht bestätigt"); return }
            becomeReady()
        }
    }

    private fun becomeReady() { state = State.READY; events.ready(peerId, peerName) }

    private fun reject(why: String) {
        runCatching { out(Msg(Bridge.T.ERROR, mapOf("msg" to why))) }
        close(why)
    }

    /** Sends app data; only in READY. */
    fun sendData(type: String, data: Map<String, Any?>): Boolean {
        if (state != State.READY) return false
        out(Msg(type, data)); return true
    }

    fun ping() { if (state == State.READY) out(Msg(Bridge.T.PING, mapOf("sent" to now()))) }

    /** Call every second or so: heartbeat and dead-link detection. */
    fun tick() {
        if (state == State.CLOSED) return
        val t = now()
        val limit = if (state == State.PAIRING) 300_000L else timeoutMs     // the user types the code meanwhile
        if (t - lastRx > limit) { close("keine Nachricht seit ${(t - lastRx) / 1000} s"); return }
        if (state != State.READY && t - lastRx > 20_000 && state != State.PAIRING) { close("Anmeldung dauert zu lange"); return }
        if (state == State.READY && t - lastTx >= heartbeatMs) out(Msg(Bridge.T.HEARTBEAT))
    }

    /**
     * HMAC over a label and both nonces. The sender puts its own nonce first; [peerFirst] computes what
     * the other side must have sent.
     */
    private fun proof(key: ByteArray, label: String, peerFirst: Boolean = false): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        mac.update(label.toByteArray())
        if (peerFirst) { mac.update(peerNonce); mac.update(myNonce) } else { mac.update(myNonce); mac.update(peerNonce) }
        return mac.doFinal()
    }

    private fun newCode(): String = "%06d".format(rnd.nextInt(1_000_000))
    private fun b64(b: ByteArray) = Base64.getEncoder().encodeToString(b)
}

/** Pairing code and wrong attempts of the radio, kept across connections. */
class Pairing { @Volatile var code: String? = null; @Volatile var failures = 0 }

/** Wait before the next connection attempt: 1, 2, 4 … 30 s, reset after a good session. */
class Backoff(private val maxMs: Long = 30_000) {
    private var n = 0
    fun next(): Long = minOf(maxMs, 1000L shl minOf(n++, 5))
    fun reset() { n = 0 }
}
