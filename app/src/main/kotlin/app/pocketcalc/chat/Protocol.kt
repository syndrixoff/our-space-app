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
    /** How long replaced prekeys are kept, for messages that were already on their way with them. */
    const val OLD_PREKEYS_MS = 7 * 24 * 60 * 60_000L
    private const val SIGNAL_DEVICE = 1

    fun address(deviceId: UUID) = SignalProtocolAddress(deviceId.toString(), SIGNAL_DEVICE)

    fun newIdentity(): Identity =
        Identity(IdentityKeyPair.generate(), 1 + SecureRandom().nextInt(0x3FFF_FFFE), UUID.randomUUID(), Ed25519.generateSeed())

    /**
     * Creates the signed and Kyber prekeys the invite publishes, after any that are there: the newest pair is the one
     * invites carry. Call once the identity is stored, and again when a pairing has used them ([prekeysAreUsed]).
     */
    fun installPrekeys(store: SignalProtocolStore, now: Long = System.currentTimeMillis()) {
        val identity = store.identityKeyPair
        val id = (store.loadSignedPreKeys().maxOfOrNull { it.id } ?: 0) + 1
        val signed = ECKeyPair.generate()
        store.storeSignedPreKey(id, SignedPreKeyRecord(id, now, signed, identity.privateKey.calculateSignature(signed.publicKey.serialize())))
        val kyber = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
        store.storeKyberPreKey(id, KyberPreKeyRecord(id, now, kyber, identity.privateKey.calculateSignature(kyber.publicKey.serialize())))
    }

    /**
     * Whether the only prekeys here are the ones the pairing at [pairedAt] was made with. Whoever has recorded the first
     * messages and gets hold of them later could read those, so they have to go once both phones have a session.
     */
    fun prekeysAreUsed(store: SignalProtocolStore, pairedAt: Long): Boolean =
        store.loadSignedPreKeys().singleOrNull()?.let { it.timestamp <= pairedAt } == true

    /** The prekeys that were replaced long enough ago to delete. */
    fun oldPrekeys(store: SignalProtocolStore, now: Long = System.currentTimeMillis()): List<Int> {
        val all = store.loadSignedPreKeys()
        val newest = all.maxByOrNull { it.id } ?: return emptyList()
        return if (now - newest.timestamp < OLD_PREKEYS_MS) emptyList() else all.map { it.id }.filter { it != newest.id }
    }

    /** An ordinary message, not one that starts a session: the partner has heard from us and needs our prekeys no more. */
    fun isFromSession(envelope: ByteArray): Boolean = envelope.isNotEmpty() && envelope[0].toInt() == CiphertextMessage.WHISPER_TYPE

    /** This phone's invite: where to reach it and every key the partner must pin. */
    fun invite(store: SignalProtocolStore, identity: Identity, onionHost: String): Invite {
        val signed = store.loadSignedPreKeys().maxBy { it.id }
        val kyber = store.loadKyberPreKey(signed.id)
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
