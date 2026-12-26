package app.pocketcalc.pairing

import app.pocketcalc.crypto.Ed25519
import java.nio.ByteBuffer
import java.util.UUID
import org.signal.libsignal.protocol.IdentityKey

/**
 * What one partner's phone shows as a QR code and the other scans, in person.
 *
 * It carries everything needed to reach and trust the partner with no server: their onion address,
 * the Ed25519 key that signs every Tor request, and their Signal identity and prekeys (one classical,
 * one post-quantum Kyber-1024). The whole invite is signed by the device key, and each prekey is
 * signed by the Signal identity, so a tampered QR fails to parse.
 *
 * Successor to Crypto Pigeon's `pigeon://invite` v2, minus the public UID and username
 * (a couple has no directory to look anyone up in) and in fixed-width binary instead of JSON.
 */
class Invite(
    val onionHost: String,
    val deviceId: UUID,
    val registrationId: Int,
    val deviceAuthKey: ByteArray,
    val identityKey: ByteArray,
    val signedPrekey: SignedKey,
    val kyberPrekey: SignedKey,
) {
    class SignedKey(val id: Int, val publicKey: ByteArray, val signature: ByteArray)

    init {
        require(ONION.matches(onionHost)) { "invalid onion host" }
        require(registrationId in 1..0x3FFF_FFFF) { "invalid registration id" }
        require(deviceAuthKey.size == Ed25519.KEY_SIZE) { "invalid device key" }
        require(identityKey.size == EC_KEY_SIZE) { "invalid identity key" }
        require(signedPrekey.id >= 0 && signedPrekey.publicKey.size == EC_KEY_SIZE && signedPrekey.signature.size == SIGNATURE_SIZE) { "invalid signed prekey" }
        require(kyberPrekey.id >= 0 && kyberPrekey.publicKey.size == KYBER_KEY_SIZE && kyberPrekey.signature.size == SIGNATURE_SIZE) { "invalid Kyber prekey" }
    }

    /** The exact bytes covered by the device signature. */
    fun body(): ByteArray = ByteBuffer.allocate(BODY_SIZE).apply {
        put(VERSION)
        put(onionHost.removeSuffix(".onion").encodeToByteArray())
        putLong(deviceId.mostSignificantBits)
        putLong(deviceId.leastSignificantBits)
        putInt(registrationId)
        put(deviceAuthKey)
        put(identityKey)
        putInt(signedPrekey.id); put(signedPrekey.publicKey); put(signedPrekey.signature)
        putInt(kyberPrekey.id); put(kyberPrekey.publicKey); put(kyberPrekey.signature)
    }.array()

    /** Signs with the device's Ed25519 seed. The result is what goes into the QR code. */
    fun sign(deviceAuthSeed: ByteArray): ByteArray {
        require(Ed25519.publicKey(deviceAuthSeed).contentEquals(deviceAuthKey)) { "seed does not match device key" }
        val body = body()
        return body + Ed25519.sign(deviceAuthSeed, DOMAIN + body)
    }

    companion object {
        private const val VERSION: Byte = 1
        private val DOMAIN = "pc-invite-v1".encodeToByteArray()
        private val ONION = Regex("[a-z2-7]{56}\\.onion")
        private const val EC_KEY_SIZE = 33
        private const val KYBER_KEY_SIZE = 1569
        private const val SIGNATURE_SIZE = 64
        private const val BODY_SIZE = 1 + 56 + 16 + 4 + Ed25519.KEY_SIZE + EC_KEY_SIZE +
            (4 + EC_KEY_SIZE + SIGNATURE_SIZE) + (4 + KYBER_KEY_SIZE + SIGNATURE_SIZE)
        const val SIGNED_SIZE = BODY_SIZE + Ed25519.SIGNATURE_SIZE

        /** Parses and fully verifies a scanned invite. Throws on any malformed or forged input. */
        fun parse(signed: ByteArray): Invite {
            require(signed.size == SIGNED_SIZE) { "wrong invite size" }
            val body = signed.copyOfRange(0, BODY_SIZE)
            val signature = signed.copyOfRange(BODY_SIZE, SIGNED_SIZE)
            val buffer = ByteBuffer.wrap(body)
            require(buffer.get() == VERSION) { "unsupported invite version" }
            fun bytes(size: Int) = ByteArray(size).also { buffer.get(it) }
            val invite = Invite(
                onionHost = bytes(56).decodeToString() + ".onion",
                deviceId = UUID(buffer.long, buffer.long),
                registrationId = buffer.int,
                deviceAuthKey = bytes(Ed25519.KEY_SIZE),
                identityKey = bytes(EC_KEY_SIZE),
                signedPrekey = SignedKey(buffer.int, bytes(EC_KEY_SIZE), bytes(SIGNATURE_SIZE)),
                kyberPrekey = SignedKey(buffer.int, bytes(KYBER_KEY_SIZE), bytes(SIGNATURE_SIZE)),
            )
            if (!Ed25519.verify(invite.deviceAuthKey, DOMAIN + body, signature)) throw SecurityException("invalid invite signature")
            val identity = IdentityKey(invite.identityKey, 0).publicKey
            for (prekey in listOf(invite.signedPrekey, invite.kyberPrekey)) {
                if (!identity.verifySignature(prekey.publicKey, prekey.signature)) throw SecurityException("invalid prekey signature")
            }
            return invite
        }
    }
}
