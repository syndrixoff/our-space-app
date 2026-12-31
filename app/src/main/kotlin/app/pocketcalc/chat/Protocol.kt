package app.pocketcalc.chat

import app.pocketcalc.crypto.Crypto
import app.pocketcalc.crypto.Ed25519
import app.pocketcalc.crypto.EnvelopePadding
import app.pocketcalc.pairing.Invite
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.UUID
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.SessionBuilder
import org.signal.libsignal.protocol.SessionCipher
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.UntrustedIdentityException
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.fingerprint.NumericFingerprintGenerator
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType
import org.signal.libsignal.protocol.kem.KEMPublicKey
import org.signal.libsignal.protocol.message.CiphertextMessage
import org.signal.libsignal.protocol.message.PreKeySignalMessage
import org.signal.libsignal.protocol.message.SignalMessage
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyBundle
import org.signal.libsignal.protocol.state.SignalProtocolStore
import org.signal.libsignal.protocol.state.SignedPreKeyRecord

/** This phone's long-term identity: created once per vault, never leaves it. */
class Identity(val keyPair: IdentityKeyPair, val registrationId: Int, val deviceId: UUID, val authSeed: ByteArray) {
    val authKey: ByteArray get() = Ed25519.publicKey(authSeed)
}

/**
 * The Signal-protocol parts of the chat, as in Crypto Pigeon: identities, the prekeys an invite
 * carries (one signed EC prekey and one post-quantum Kyber-1024 prekey), PQXDH sessions built from
 * a partner's invite, Double Ratchet encryption, and the 60-digit safety number.
 */
object Protocol {
    private const val PREKEY_ID = 1
    private const val SIGNAL_DEVICE = 1

    fun address(deviceId: UUID) = SignalProtocolAddress(deviceId.toString(), SIGNAL_DEVICE)

    fun newIdentity(): Identity =
        Identity(IdentityKeyPair.generate(), 1 + SecureRandom().nextInt(0x3FFF_FFFE), UUID.randomUUID(), Ed25519.generateSeed())

    /** Creates the signed and Kyber prekeys the invite publishes. Call once, after the identity is stored. */
    fun installPrekeys(store: SignalProtocolStore) {
        val identity = store.identityKeyPair
        val now = System.currentTimeMillis()
        val signed = ECKeyPair.generate()
        store.storeSignedPreKey(PREKEY_ID, SignedPreKeyRecord(PREKEY_ID, now, signed, identity.privateKey.calculateSignature(signed.publicKey.serialize())))
        val kyber = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
        store.storeKyberPreKey(PREKEY_ID, KyberPreKeyRecord(PREKEY_ID, now, kyber, identity.privateKey.calculateSignature(kyber.publicKey.serialize())))
    }

    /** This phone's invite: where to reach it and every key the partner must pin. */
    fun invite(store: SignalProtocolStore, identity: Identity, onionHost: String): Invite {
        val signed = store.loadSignedPreKey(PREKEY_ID)
        val kyber = store.loadKyberPreKey(PREKEY_ID)
        return Invite(
            onionHost = onionHost,
            deviceId = identity.deviceId,
            registrationId = identity.registrationId,
            deviceAuthKey = identity.authKey,
            identityKey = identity.keyPair.publicKey.serialize(),
            signedPrekey = Invite.SignedKey(signed.id, signed.keyPair.publicKey.serialize(), signed.signature),
            kyberPrekey = Invite.SignedKey(kyber.id, kyber.keyPair.publicKey.serialize(), kyber.signature),
        )
    }

    /** Starts a PQXDH session to the partner from their (already signature-checked) invite. */
    fun establish(store: SignalProtocolStore, local: UUID, partner: Invite) {
        val bundle = PreKeyBundle(
            partner.registrationId, SIGNAL_DEVICE,
            -1, null, // no one-time prekey: invites are exchanged in person, not fetched from a server
            partner.signedPrekey.id, ECPublicKey(partner.signedPrekey.publicKey), partner.signedPrekey.signature,
            IdentityKey(partner.identityKey, 0),
            partner.kyberPrekey.id, KEMPublicKey(partner.kyberPrekey.publicKey), partner.kyberPrekey.signature,
        )
        SessionBuilder(store, address(partner.deviceId), address(local)).process(bundle)
    }

    /** Pads, then encrypts. The first byte records the Signal message type. */
    fun encrypt(store: SignalProtocolStore, local: UUID, partner: UUID, plaintext: ByteArray): ByteArray {
        val padded = EnvelopePadding.encode(plaintext)
        try {
            val message = SessionCipher(store, address(local), address(partner)).encrypt(padded)
            return byteArrayOf(message.type.toByte()) + message.serialize()
        } finally {
            Crypto.wipe(padded)
        }
    }

    fun decrypt(store: SignalProtocolStore, local: UUID, partner: UUID, envelope: ByteArray): ByteArray {
        require(envelope.size >= 2) { "empty envelope" }
        val body = envelope.copyOfRange(1, envelope.size)
        val cipher = SessionCipher(store, address(local), address(partner))
        val padded = when (envelope[0].toInt()) {
            CiphertextMessage.PREKEY_TYPE -> cipher.decrypt(PreKeySignalMessage(body))
            CiphertextMessage.WHISPER_TYPE -> cipher.decrypt(SignalMessage(body))
            else -> throw IllegalArgumentException("unsupported message type")
        }
        try {
            return EnvelopePadding.decode(padded)
        } finally {
            Crypto.wipe(padded)
        }
    }

    /** Whether a message was refused because it was made with another identity key than the partner's. */
    fun isChangedIdentity(why: Throwable): Boolean =
        generateSequence(why) { it.cause }.take(8).any { it is UntrustedIdentityException || it is SecurityException }

    /**
     * The 60-digit safety number, identical on both phones. Comparing it in person proves that
     * nobody swapped keys during pairing.
     */
    fun safetyNumber(localId: UUID, localKey: IdentityKey, partnerId: UUID, partnerKey: IdentityKey): String =
        NumericFingerprintGenerator(5200)
            .createFor(2, uuidBytes(localId), localKey, uuidBytes(partnerId), partnerKey)
            .displayableFingerprint.displayText

    private fun uuidBytes(id: UUID): ByteArray =
        ByteBuffer.allocate(16).putLong(id.mostSignificantBits).putLong(id.leastSignificantBits).array()
}
