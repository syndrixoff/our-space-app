package app.pocketcalc.transport

import app.pocketcalc.crypto.Crypto
import app.pocketcalc.crypto.Ed25519
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.Base64

/**
 * Authentication for requests between the two phones over Tor, as in Crypto Pigeon: every request
 * is signed with the sender's device key, pinned from their invite, over the sender id, time,
 * a random nonce, the method, the path and the exact body. Anyone else who finds the onion address
 * is turned away before anything is decrypted.
 */
object PeerAuth {
    const val ENVELOPE_PATH = "/p2p/v1/envelopes"
    /** "I'm online": keeps the connection between the two phones open and warm. */
    const val PING_PATH = "/p2p/v1/ping"
    /** Opens a live stream for an accepted call; the request carries the call's id. */
    const val CALL_PATH = "/p2p/v1/call"
    /**
     * Pairing with one scan ([app.pocketcalc.pairing.PairRequest]): a request to pair, and the answer to it. The one
     * path a phone that isn't pinned may use, and only while the Pair screen is open on a phone with no partner.
     */
    const val PAIR_PATH = "/p2p/v1/pair"
    const val MAX_BODY = 768 * 1024
    /** Requests older or newer than this are refused, so a captured one can't be replayed later. */
    const val CLOCK_WINDOW_MS = 600_000L
    const val NONCE_RETENTION_MS = 2 * CLOCK_WINDOW_MS
    private val NONCE = Regex("[a-f0-9]{32}")
    private val SIGNATURE = Regex("[A-Za-z0-9+/]{86}==")

    fun signingBytes(sender: String, time: Long, nonce: String, method: String, path: String, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { data ->
            data.writeUTF("pc-onion-request-v1")
            data.writeUTF(sender)
            data.writeLong(time)
            data.writeUTF(nonce)
            data.writeUTF(method)
            data.writeUTF(path)
            data.write(Crypto.sha256(body))
        }
        return out.toByteArray()
    }

    fun newNonce(): String = Crypto.random(16).joinToString("") { "%02x".format(it) }

    fun sign(seed: ByteArray, sender: String, time: Long, nonce: String, method: String, path: String, body: ByteArray): String =
        Base64.getEncoder().encodeToString(Ed25519.sign(seed, signingBytes(sender, time, nonce, method, path, body)))

    fun verify(key: ByteArray, signature: String?, sender: String, time: Long, nonce: String?, method: String, path: String, body: ByteArray): Boolean {
        if (signature == null || nonce == null || !SIGNATURE.matches(signature) || !NONCE.matches(nonce)) return false
        return Ed25519.verify(key, signingBytes(sender, time, nonce, method, path, body), Base64.getDecoder().decode(signature))
    }

    fun inWindow(now: Long, time: Long): Boolean = time in (now - CLOCK_WINDOW_MS)..(now + CLOCK_WINDOW_MS)
}

/** Token bucket: [burst] requests at once, refilled at [perSecond]. */
class RateBucket(private val clock: () -> Long, private val burst: Int, private val perSecond: Int) {
    private var last = clock()
    private var tokens = burst.toDouble()

    @Synchronized
    fun take(): Boolean {
        val now = clock()
        tokens = minOf(burst.toDouble(), tokens + maxOf(0L, now - last) * perSecond / 1000.0)
        last = now
        if (tokens < 1) return false
        tokens--
        return true
    }
}
