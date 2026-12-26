package app.pocketcalc.activation

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/** The key a download gets bound to: made in the Android Keystore, and it can't leave this phone. Off the main thread. */
object PhoneKey {
    private const val KEYSTORE = "AndroidKeyStore"
    private const val ALIAS = "settings-copy"

    private fun store() = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    /** The public half (X.509 / SPKI bytes), made on first use. */
    @Synchronized
    fun public(): ByteArray {
        store().getCertificate(ALIAS)?.let { return it.publicKey.encoded }
        return KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE).run {
            initialize(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .build(),
            )
            generateKeyPair()
        }.public.encoded
    }

    fun sign(message: ByteArray): ByteArray = Signature.getInstance(Activation.ALGORITHM).run {
        initSign(store().getKey(ALIAS, null) as PrivateKey)
        update(message)
        sign()
    }
}
