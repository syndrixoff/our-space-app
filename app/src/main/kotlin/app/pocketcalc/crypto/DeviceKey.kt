package app.pocketcalc.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Seals bytes so they can be opened only where [open] has the same key. */
interface Sealer {
    fun seal(plaintext: ByteArray, aad: String): ByteArray

    /** Throws if the bytes were sealed elsewhere, with different [aad], or tampered with. */
    fun open(bytes: ByteArray, aad: String): ByteArray
}

/**
 * AES-256-GCM with a key that lives in the Android Keystore (secure hardware where the phone has it)
 * and can never be exported. Data sealed here can only be opened on this phone, by this app.
 */
class DeviceKey(private val alias: String) : Sealer {
    override fun seal(plaintext: ByteArray, aad: String): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(aad.encodeToByteArray())
        return Sealed(cipher.iv, cipher.doFinal(plaintext)).toBytes()
    }

    override fun open(bytes: ByteArray, aad: String): ByteArray {
        val sealed = Sealed.fromBytes(bytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(Sealed.TAG_SIZE * 8, sealed.nonce))
        cipher.updateAAD(aad.encodeToByteArray())
        return cipher.doFinal(sealed.ciphertext)
    }

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(alias, null) as SecretKey?)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            generateKey()
        }
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
