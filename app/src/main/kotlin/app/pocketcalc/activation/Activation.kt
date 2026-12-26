package app.pocketcalc.activation

import app.pocketcalc.BuildConfig
import app.pocketcalc.crypto.Crypto
import app.pocketcalc.crypto.Ed25519
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.UUID
import org.json.JSONObject

/**
 * One download, one phone. The first time the space is opened, the phone sends its download's code ([ApkCode]) and
 * the public half of a key from its own Keystore ([PhoneKey]) to the website, over Tor. The answer is a receipt: the
 * website's signature over that key. It's kept in the vault and checked here from then on, with no network.
 *
 * When two phones pair, each shows its receipt and signs its own invite, for that one other phone, with the same key.
 * A receipt copied to another phone is therefore worth nothing: the key can't leave the phone it was made on.
 *
 * It's off ([enabled] is false) in builds without a website key (-PactivationKey), so anyone can build the app from
 * its source and use it; such builds pair with each other.
 */
class Activation(private val serverKey: ByteArray?) {
    val enabled: Boolean get() = serverKey != null

    /** Whether [receipt] was given to the phone with [phoneKey]. */
    fun fits(receipt: ByteArray, phoneKey: ByteArray): Boolean =
        serverKey != null && receipt.size == Ed25519.SIGNATURE_SIZE && Ed25519.verify(serverKey, RECEIPT + Crypto.sha256(phoneKey), receipt)

    /** What goes with [signedInvite] to the phone [to]; [sign] uses the key the receipt is for. */
    fun proof(receipt: ByteArray, phoneKey: ByteArray, signedInvite: ByteArray, to: UUID, sign: (ByteArray) -> ByteArray): String =
        listOf(receipt, phoneKey, sign(pairing(signedInvite, to))).joinToString(".") { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

    /** Whether [proof], which came with [signedInvite] to this phone, [me], is from an activated phone. */
    fun check(proof: String?, signedInvite: ByteArray, me: UUID): Boolean {
        if (!enabled) return true
        return runCatching {
            val (receipt, phoneKey, signature) = proof!!.split('.').also { require(it.size == 3) }.map { Base64.getUrlDecoder().decode(it) }
            fits(receipt, phoneKey) && Signature.getInstance(ALGORITHM).run {
                initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(phoneKey)))
                update(pairing(signedInvite, me))
                verify(signature)
            }
        }.getOrDefault(false)
    }

    private fun pairing(signedInvite: ByteArray, to: UUID): ByteArray =
        PAIRING + Crypto.sha256(signedInvite) + ByteBuffer.allocate(16).putLong(to.mostSignificantBits).putLong(to.leastSignificantBits).array()

    /** How asking the website went. */
    enum class Result { DONE, USED, NO_CODE }

    companion object {
        const val HOST = "www.syndrix.tech"
        const val PATH = "/api/apps/our-space/activate"
        const val ALGORITHM = "SHA256withECDSA"
        private val RECEIPT = "our-space-activation-v1\u0000".encodeToByteArray()
        private val PAIRING = "our-space-pairing-v1\u0000".encodeToByteArray()

        /** This build's. */
        val current = Activation(BuildConfig.ACTIVATION_KEY.takeIf { it.isNotEmpty() }?.let { Base64.getDecoder().decode(it) })

        fun request(code: String, phoneKey: ByteArray): ByteArray =
            JSONObject().put("code", code).put("key", Base64.getEncoder().encodeToString(phoneKey)).toString().encodeToByteArray()

        fun receiptIn(reply: ByteArray): ByteArray? =
            runCatching { Base64.getDecoder().decode(JSONObject(reply.decodeToString()).getString("receipt")) }.getOrNull()
    }
}
