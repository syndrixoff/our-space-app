package app.pocketcalc.activation

import app.pocketcalc.pairing.PairRequest
import java.io.File
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The files in resources/activation were made by the website's own code, with keys used nowhere else. */
class ActivationTest {
    private fun file(name: String) = File(javaClass.getResource("/activation/$name")!!.toURI())
    private val vector = JSONObject(file("vector.json").readText())
    private fun bytes(name: String) = Base64.getDecoder().decode(vector.getString(name))
    private val phoneKey = bytes("phonePublic")
    private val receipt = Activation.receiptIn(vector.getJSONObject("reply").toString().encodeToByteArray())!!
    private val site = Activation(bytes("server"))
    private val me = UUID.randomUUID()
    private val invite = ByteArray(1900) { it.toByte() }
    private fun sign(message: ByteArray) = Signature.getInstance(Activation.ALGORITHM).run {
        initSign(KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(bytes("phonePrivate"))))
        update(message)
        sign()
    }

    @Test fun `reads the code the website put in, and only that`() {
        assertEquals(vector.getString("code"), ApkCode.read(file("stamped.bin")))
        assertNull(ApkCode.read(file("plain.bin")))
        assertNull(ApkCode.read(file("vector.json")))
        assertNull(ApkCode.read(File("nowhere")))
    }

    @Test fun `a receipt fits its own phone only`() {
        assertTrue(site.fits(receipt, phoneKey))
        assertFalse(site.fits(receipt, phoneKey.copyOf().also { it[60] = (it[60] + 1).toByte() }))
        assertFalse(site.fits(ByteArray(64), phoneKey))
        assertFalse(site.fits(ByteArray(3), phoneKey))
        assertFalse(Activation(null).fits(receipt, phoneKey))
    }

    @Test fun `a proof holds for one invite and one other phone`() {
        val proof = site.proof(receipt, phoneKey, invite, me, ::sign)
        assertTrue(site.check(proof, invite, me))
        assertFalse("shown to another phone", site.check(proof, invite, UUID.randomUUID()))
        assertFalse("with another invite", site.check(proof, invite.reversedArray(), me))
        assertFalse("receipt copied without its key", site.check(site.proof(receipt, phoneKey, invite, me) { sign(ByteArray(1)) }, invite, me))
        assertFalse("receipt from elsewhere", site.check(site.proof(ByteArray(64), phoneKey, invite, me, ::sign), invite, me))
        for (bad in listOf(null, "", "a.b", "a.b.c", "$proof.x")) assertFalse(site.check(bad, invite, me))
    }

    @Test fun `builds without a website key ask for nothing`() {
        assertFalse(Activation(null).enabled)
        assertTrue(Activation(null).check(null, invite, me))
    }

    @Test fun `the proof travels with the pairing messages and leaves room`() {
        val proof = site.proof(receipt, phoneKey, invite, me, ::sign)
        val request = PairRequest.body(me, invite, "N".repeat(PairRequest.MAX_NAME), proof)
        assertTrue(request.size < PairRequest.MAX_BODY)
        for (message in listOf(request, PairRequest.waiting(invite, "Kiwi", proof), PairRequest.answer(true, "Kiwi", invite, proof))) {
            assertTrue(site.check(PairRequest.proofIn(message), PairRequest.inviteIn(message)!!, me))
        }
        assertNull("an older app sends none", PairRequest.proofIn(PairRequest.body(me, invite, null)))
    }
}
