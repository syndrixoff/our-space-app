package app.pocketcalc.data

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.annotation.RequiresApi
import app.pocketcalc.crypto.Crypto
import app.pocketcalc.crypto.Sealed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.coroutines.resume

/**
 * A second way into the vault, off until its owner turns it on: a copy of the data key, sealed by a Keystore key that
 * the phone's secure hardware uses only right after a fingerprint, or a face the phone rates as strong ("class 3"; most
 * Android face unlocks aren't, and then only a fingerprint works). The yes comes from that hardware, not from this app.
 *
 * Adding a fingerprint or face to the phone destroys the key, so nobody gets in by adding their own. After too many
 * wrong codes ([pause]) only the passphrase opens the vault, until it has once.
 */
object Finger {
    enum class Result { DONE, CANCELLED, CHANGED, FAILED }

    private const val ALIAS = "settings-touch"
    private const val FILE = "t.bin"
    private const val AAD = "pc-vault-touch-v1"
    private const val PREFS = "settings"
    private const val PAUSED = "tp"

    /** True if this phone has what it takes, with a fingerprint or strong face already added. Android 11 or later. */
    fun possible(context: Context): Boolean = Build.VERSION.SDK_INT >= 30 &&
        context.getSystemService(BiometricManager::class.java)?.canAuthenticate(BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

    fun isOn(context: Context): Boolean = file(context).exists()

    /** May be used at the unlock screen now. */
    fun ready(context: Context): Boolean = isOn(context) && !prefs(context).getBoolean(PAUSED, false) && possible(context)

    /** From now on the passphrase is needed, until [resume]. */
    fun pause(context: Context) {
        if (isOn(context)) prefs(context).edit().putBoolean(PAUSED, true).commit()
    }

    /** The passphrase was right. */
    fun resume(context: Context) {
        if (prefs(context).contains(PAUSED)) prefs(context).edit().remove(PAUSED).commit()
    }

    fun turnOff(context: Context) {
        file(context).delete()
        resume(context)
        runCatching { keyStore().deleteEntry(ALIAS) }
    }

    /** Asks for the finger, then keeps the sealed copy. The vault must be open, and its passphrase just checked. */
    suspend fun turnOn(context: Context): Result {
        if (Build.VERSION.SDK_INT < 30) return Result.FAILED
        turnOff(context)
        return attempt(context) {
            val cipher = withContext(Dispatchers.Default) { Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, newKey()) } }
            val allowed = ask(context, cipher, "Cancel") ?: return@attempt Result.CANCELLED
            withContext(Dispatchers.Default) {
                allowed.updateAAD(AAD.encodeToByteArray())
                val sealed = Session.withDataKey { Sealed(allowed.iv, allowed.doFinal(it)) }
                writeAtomically(file(context), sealed.toBytes())
            }
            Result.DONE
        }.also { if (it != Result.DONE) turnOff(context) }
    }

    /** Asks for the finger and opens the vault with it. */
    suspend fun unlock(context: Context): Result {
        if (Build.VERSION.SDK_INT < 30) return Result.FAILED
        val result = attempt(context) {
            val sealed = Sealed.fromBytes(file(context).readBytes())
            val cipher = withContext(Dispatchers.Default) {
                val key = keyStore().getKey(ALIAS, null) as SecretKey? ?: return@withContext null
                Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(Sealed.TAG_SIZE * 8, sealed.nonce)) }
            } ?: return@attempt Result.CHANGED
            val allowed = ask(context, cipher, "Use passphrase") ?: return@attempt Result.CANCELLED
            withContext(Dispatchers.Default) {
                allowed.updateAAD(AAD.encodeToByteArray())
                val key = allowed.doFinal(sealed.ciphertext)
                try {
                    Session.unlockWith(key)
                } finally {
                    Crypto.wipe(key)
                }
            }
            Result.DONE
        }
        // A fingerprint or face was added, or all were removed: the key is gone for good.
        if (result == Result.CHANGED) turnOff(context)
        return result
    }

    private suspend fun attempt(context: Context, work: suspend () -> Result): Result = try {
        work()
    } catch (stopped: kotlinx.coroutines.CancellationException) {
        throw stopped
    } catch (changed: KeyPermanentlyInvalidatedException) {
        Result.CHANGED
    } catch (failed: Exception) {
        Result.FAILED
    }

    /** The cipher, allowed to work once, or null if there was no yes. Android counts wrong fingers and shuts itself off. */
    @RequiresApi(30)
    private suspend fun ask(context: Context, cipher: Cipher, otherwise: String): Cipher? = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { waiting ->
            val cancel = CancellationSignal()
            waiting.invokeOnCancellation { cancel.cancel() }
            fun answer(with: Cipher?) { if (waiting.isActive) waiting.resume(with) }
            // Android shows this over the app, so it says nothing about what is being opened.
            BiometricPrompt.Builder(activity(context))
                .setTitle("Unlock")
                .setAllowedAuthenticators(BIOMETRIC_STRONG)
                .setNegativeButton(otherwise, context.mainExecutor) { _, _ -> answer(null) }
                .build()
                .authenticate(BiometricPrompt.CryptoObject(cipher), cancel, context.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = answer(result.cryptoObject?.cipher)
                    override fun onAuthenticationError(code: Int, message: CharSequence?) = answer(null)
                })
        }
    }

    private fun activity(context: Context): Context =
        generateSequence(context) { (it as? ContextWrapper)?.baseContext }.firstOrNull { it is Activity } ?: context

    @RequiresApi(30)
    private fun newKey(): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
        init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setUserAuthenticationRequired(true)
                // 0: one yes, one use.
                .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                .setInvalidatedByBiometricEnrollment(true)
                .setUnlockedDeviceRequired(true)
                .build(),
        )
        generateKey()
    }

    private fun keyStore() = KeyStore.getInstance(KEYSTORE).apply { load(null) }
    private fun file(context: Context) = File(context.noBackupFilesDir, FILE)
    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private const val KEYSTORE = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
}
