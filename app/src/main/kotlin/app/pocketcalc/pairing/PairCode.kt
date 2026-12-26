package app.pocketcalc.pairing

import app.pocketcalc.crypto.Crypto
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

/**
 * What the QR code shows: where to reach this phone, which phone it is, and a fingerprint (SHA-256) of its full signed
 * [Invite]. A hundred bytes instead of nearly two thousand, so any camera reads it at a glance.
 *
 * The phone that scans it asks to pair over Tor ([PairRequest]) and gets the full invite in the reply; it's used only
 * if it matches the fingerprint, so nobody between the phones can swap it. The fingerprint came off the screen in
 * person, so this is as safe as carrying the whole invite in the code, and the safety number still confirms it.
 */
class PairCode(val onionHost: String, val deviceId: UUID, val fingerprint: ByteArray) {
    init {
        require(ONION.matches(onionHost)) { "invalid onion host" }
        require(fingerprint.size == FINGERPRINT_SIZE) { "invalid fingerprint" }
    }

    /** Whether [signedInvite] is the invite this code was made from. */
    fun matches(signedInvite: ByteArray): Boolean = MessageDigest.isEqual(fingerprint, Crypto.sha256(signedInvite))

    /** The code as text: what the QR code holds, and what "Copy" gives. */
    fun encode(): String {
        val bytes = ByteBuffer.allocate(SIZE).apply {
            put(VERSION)
            put(onionHost.removeSuffix(".onion").encodeToByteArray())
            putLong(deviceId.mostSignificantBits)
            putLong(deviceId.leastSignificantBits)
            put(fingerprint)
        }.array()
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    companion object {
        private const val VERSION: Byte = 2
        private const val FINGERPRINT_SIZE = 32
        private const val SIZE = 1 + 56 + 16 + FINGERPRINT_SIZE
        private val ONION = Regex("[a-z2-7]{56}\\.onion")

        /** The code for this phone, from its own signed invite. */
        fun of(invite: Invite, signedInvite: ByteArray) = PairCode(invite.onionHost, invite.deviceId, Crypto.sha256(signedInvite))

        /** The code in scanned or pasted [text]; null if it isn't one (it may be an older, full invite). */
        fun decode(text: String): PairCode? = runCatching {
            val bytes = Base64.getUrlDecoder().decode(text.filterNot(Char::isWhitespace))
            if (bytes.size != SIZE || bytes[0] != VERSION) return null
            val buffer = ByteBuffer.wrap(bytes, 1, SIZE - 1)
            val onion = ByteArray(56).also { buffer.get(it) }.decodeToString() + ".onion"
            val id = UUID(buffer.long, buffer.long)
            PairCode(onion, id, ByteArray(FINGERPRINT_SIZE).also { buffer.get(it) })
        }.getOrNull()
    }
}
