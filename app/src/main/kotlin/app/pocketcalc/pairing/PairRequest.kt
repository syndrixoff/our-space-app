package app.pocketcalc.pairing

import java.util.Base64
import java.util.UUID
import org.json.JSONObject

/**
 * Pairing with one scan. You scan your partner's code ([PairCode]); your phone sends their phone a request carrying
 * your own signed invite and your name, and they accept or decline it on their phone. Their reply carries their full
 * invite, which your phone checks against the code's fingerprint. Accepting pins you there exactly as if they had
 * scanned your code, and you then compare the safety number in person, as before.
 *
 * A request is only taken while their Pair screen is open and they have no partner, from a phone that proves it
 * scanned their code: it names their device id (which is only in the code) and is signed with the device key inside
 * the invite it carries. Nothing is stored until they accept.
 */
object PairRequest {
    /** Big enough for an invite as text, a name and the wrapping; anything larger is refused before it's read. */
    const val MAX_BODY = 8 * 1024
    /** A name, at most this many characters. */
    const val MAX_NAME = 30
    /** The sender's proof that its copy of the app is activated ([app.pocketcalc.activation.Activation]). */
    private const val PROOF = "act"

    /** The request: to the phone whose code was scanned, from the phone with [signedInvite], called [name]. */
    fun body(to: UUID, signedInvite: ByteArray, name: String?, proof: String? = null): ByteArray =
        JSONObject().put("to", to.toString()).put("invite", text(signedInvite)).putName(name).putOpt(PROOF, proof).toString().encodeToByteArray()

    /**
     * The invite in a request from [sender] to this phone, [me]; null unless it names this phone, carries a valid
     * signed invite, and that invite is the sender's own.
     */
    fun parse(body: ByteArray, sender: String, me: UUID): Invite? {
        if (body.size > MAX_BODY) return null
        return runCatching {
            val json = JSONObject(body.decodeToString())
            if (json.getString("to") != me.toString()) return null
            val invite = Invite.parse(Base64.getUrlDecoder().decode(json.getString("invite")))
            invite.takeIf { it.deviceId.toString() == sender && it.deviceId != me }
        }.getOrNull()
    }

    /**
     * What a request gets back at once: "waiting for them to answer", with their phone's own [signedInvite] (checked
     * against the code that was scanned) and their [name].
     */
    fun waiting(signedInvite: ByteArray, name: String?, proof: String? = null): ByteArray =
        JSONObject().put("pending", true).put("invite", text(signedInvite)).putName(name).putOpt(PROOF, proof).toString().encodeToByteArray()

    fun isWaiting(body: ByteArray): Boolean = runCatching { JSONObject(body.decodeToString()).optBoolean("pending") }.getOrDefault(false)

    /**
     * Their answer, once they've tapped Accept or Decline, with the name they go by. (If they had already scanned your
     * code too, the request gets it at once, with their [signedInvite].)
     */
    fun answer(accepted: Boolean, name: String?, signedInvite: ByteArray? = null, proof: String? = null): ByteArray =
        JSONObject().put("accepted", accepted).putName(name).apply { if (signedInvite != null) put("invite", text(signedInvite)) }.putOpt(PROOF, proof)
            .toString().encodeToByteArray()

    /** The answer in [body], or null if it isn't one. */
    fun parseAnswer(body: ByteArray): Boolean? = runCatching {
        val json = JSONObject(body.decodeToString())
        if (json.has("accepted")) json.getBoolean("accepted") else null
    }.getOrNull()

    /** The signed invite carried in a reply, or null. */
    fun inviteIn(body: ByteArray): ByteArray? = runCatching {
        Base64.getUrlDecoder().decode(JSONObject(body.decodeToString()).getString("invite"))
    }.getOrNull()

    /** The proof of activation carried in a request or reply, or null. */
    fun proofIn(body: ByteArray): String? = runCatching { JSONObject(body.decodeToString()).getString(PROOF) }.getOrNull()

    /** The name carried in a request or reply, tidied ([cleanName]), or null. */
    fun nameIn(body: ByteArray): String? = runCatching { cleanName(JSONObject(body.decodeToString()).optString("name")) }.getOrNull()

    /**
     * A name as shown: no control characters or text-direction overrides (they could make one name look like another;
     * emoji joiners stay), spaces tidied, at most [MAX_NAME] characters; null if nothing's left.
     */
    fun cleanName(name: String?): String? {
        if (name == null) return null
        val tidy = name.filterNot { Character.isISOControl(it) || it in DIRECTION }
            .trim().replace(Regex("\\s+"), " ")
        val cut = if (tidy.codePointCount(0, tidy.length) > MAX_NAME) tidy.substring(0, tidy.offsetByCodePoints(0, MAX_NAME)).trimEnd() else tidy
        return cut.ifEmpty { null }
    }

    private val DIRECTION = setOf('‎', '‏', '؜', '‪', '‫', '‬', '‭', '‮', '⁦', '⁧', '⁨', '⁩')

    private fun text(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun JSONObject.putName(name: String?): JSONObject = apply { cleanName(name)?.let { put("name", it) } }
}
