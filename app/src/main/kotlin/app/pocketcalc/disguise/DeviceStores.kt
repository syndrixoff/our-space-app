package app.pocketcalc.disguise

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

/** Device-side wiring for [SecretCode]: SharedPreferences storage and a non-exportable Keystore HMAC key. */
object DeviceStores {
    // Neutral names: anyone listing the app's files sees ordinary settings.
    private const val PREFS = "settings"
    private const val DIGEST_KEY = "k"
    private const val MAC_ALIAS = "settings-mac"

    fun secretCode(context: Context): SecretCode {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val store = object : DigestStore {
            override fun read(): ByteArray? = prefs.getString(DIGEST_KEY, null)?.let { Base64.decode(it, Base64.NO_WRAP) }
            override fun write(digest: ByteArray) {
                prefs.edit().putString(DIGEST_KEY, Base64.encodeToString(digest, Base64.NO_WRAP)).commit()
            }
        }
        return SecretCode(store) { message -> Mac.getInstance("HmacSHA256").run { init(macKey()); doFinal(message) } }
    }

    private fun macKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(MAC_ALIAS, null) as SecretKey?)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(MAC_ALIAS, KeyProperties.PURPOSE_SIGN).build())
            generateKey()
        }
    }
}
