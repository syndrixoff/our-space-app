package app.pocketcalc.crypto

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer

/** AES-256-GCM output: a fresh 12-byte nonce and the ciphertext with its 16-byte tag. */
class Sealed(val nonce: ByteArray, val ciphertext: ByteArray) {
    fun toBytes(): ByteArray = nonce + ciphertext

    companion object {
        fun fromBytes(bytes: ByteArray): Sealed {
            require(bytes.size >= NONCE_SIZE + TAG_SIZE) { "sealed value too short" }
            return Sealed(bytes.copyOfRange(0, NONCE_SIZE), bytes.copyOfRange(NONCE_SIZE, bytes.size))
        }

        const val NONCE_SIZE = 12
        const val TAG_SIZE = 16
    }
}

/** Argon2id cost. The default matches the Crypto Pigeon vault baseline (64 MiB, 3 passes). */
data class Argon2Cost(val memoryKiB: Int = 65_536, val iterations: Int = 3, val parallelism: Int = 1) {
    init {
        require(memoryKiB in 8_192..262_144 && iterations in 1..8 && parallelism in 1..4) { "invalid Argon2 cost" }
    }
}

object Crypto {
    private val random = SecureRandom()

    fun random(size: Int): ByteArray = ByteArray(size).also(random::nextBytes)

    /** Best-effort erase. The JVM may already hold copies, so this narrows exposure rather than guaranteeing it. */
    fun wipe(vararg buffers: ByteArray?) {
        for (buffer in buffers) buffer?.fill(0)
    }

    fun sha256(vararg parts: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        for (part in parts) digest.update(part)
        return digest.digest()
    }

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)

    /** HKDF-SHA256 (RFC 5869) producing one 32-byte block, which is all any key here needs. */
    fun hkdf(material: ByteArray, salt: ByteArray, info: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        // RFC 5869: an absent salt means HashLen zero bytes.
        mac.init(SecretKeySpec(if (salt.isEmpty()) ByteArray(32) else salt, "HmacSHA256"))
        val prk = mac.doFinal(material)
        try {
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(info)
            mac.update(1.toByte())
            return mac.doFinal()
        } finally {
            wipe(prk)
        }
    }

    fun hkdf(material: ByteArray, salt: ByteArray, context: String): ByteArray =
        hkdf(material, salt, context.encodeToByteArray())

    fun argon2id(secret: ByteArray, salt: ByteArray, cost: Argon2Cost = Argon2Cost()): ByteArray {
        require(salt.size >= 16) { "salt too short" }
        val parameters = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withMemoryAsKB(cost.memoryKiB)
            .withIterations(cost.iterations)
            .withParallelism(cost.parallelism)
            .withSalt(salt)
            .build()
        try {
            val out = ByteArray(32)
            Argon2BytesGenerator().apply { init(parameters) }.generateBytes(secret, out)
            return out
        } finally {
            parameters.clear()
        }
    }

    /** Encrypts with AES-256-GCM. [aad] binds the ciphertext to its purpose so it can't be replayed elsewhere. */
    fun seal(plaintext: ByteArray, key: ByteArray, aad: String): Sealed {
        require(key.size == 32) { "key must be 32 bytes" }
        val nonce = random(Sealed.NONCE_SIZE)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(Sealed.TAG_SIZE * 8, nonce))
        cipher.updateAAD(aad.encodeToByteArray())
        return Sealed(nonce, cipher.doFinal(plaintext))
    }

    /** Throws [javax.crypto.AEADBadTagException] if the key, AAD or ciphertext is wrong. */
    fun open(sealed: Sealed, key: ByteArray, aad: String): ByteArray {
        require(key.size == 32) { "key must be 32 bytes" }
        require(sealed.nonce.size == Sealed.NONCE_SIZE && sealed.ciphertext.size >= Sealed.TAG_SIZE) { "malformed sealed value" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(Sealed.TAG_SIZE * 8, sealed.nonce))
        cipher.updateAAD(aad.encodeToByteArray())
        return cipher.doFinal(sealed.ciphertext)
    }
}

/** Ed25519 with raw 32-byte seeds and public keys. Used for device authentication, never for Signal identity. */
object Ed25519 {
    const val KEY_SIZE = 32
    const val SIGNATURE_SIZE = 64

    fun generateSeed(): ByteArray = Crypto.random(KEY_SIZE)

    fun publicKey(seed: ByteArray): ByteArray = Ed25519PrivateKeyParameters(seed, 0).generatePublicKey().encoded

    fun sign(seed: ByteArray, message: ByteArray): ByteArray = Ed25519Signer().run {
        init(true, Ed25519PrivateKeyParameters(seed, 0))
        update(message, 0, message.size)
        generateSignature()
    }

    fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != KEY_SIZE || signature.size != SIGNATURE_SIZE) return false
        return Ed25519Signer().run {
            init(false, Ed25519PublicKeyParameters(publicKey, 0))
            update(message, 0, message.size)
            verifySignature(signature)
        }
    }
}
