package app.pocketcalc.disguise

import app.pocketcalc.crypto.Crypto

/** Where the code's digest lives. Abstracted so the logic is testable off-device. */
interface DigestStore {
    fun read(): ByteArray?
    fun write(digest: ByteArray)
}

/**
 * The digits that turn the cover screen into the private space.
 *
 * This is a door, not a lock: it only hides the app. The vault behind it has its own passphrase.
 * Only an HMAC of the code is stored, keyed by [mac] (a hardware-backed Keystore key on device),
 * so copying the app's files off the phone is not enough to brute-force the code.
 */
class SecretCode(private val store: DigestStore, private val mac: (ByteArray) -> ByteArray) {
    val isSet: Boolean get() = store.read() != null

    fun set(code: String) {
        require(isValid(code)) { "code must be $MIN_LENGTH-$MAX_LENGTH digits" }
        store.write(digest(code))
    }

    fun matches(candidate: String): Boolean {
        if (!isValid(candidate)) return false
        val stored = store.read() ?: return false
        return Crypto.constantTimeEquals(stored, digest(candidate))
    }

    private fun digest(code: String): ByteArray = mac("pc-door-v1:$code".encodeToByteArray())

    companion object {
        const val MIN_LENGTH = 6
        const val MAX_LENGTH = 12

        fun isValid(code: String): Boolean = code.length in MIN_LENGTH..MAX_LENGTH && code.all { it in '0'..'9' }
    }
}
