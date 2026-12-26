package app.pocketcalc.pairing

import app.pocketcalc.crypto.Ed25519
import app.pocketcalc.transport.PeerAuth
import java.util.Base64
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType

class PairRequestTest {
    /** A phone: its device key, and its signed invite. */
    private class Phone {
        val seed = Ed25519.generateSeed()
        val id: UUID = UUID.randomUUID()
        private val identity = IdentityKeyPair.generate()
        val signed: ByteArray = run {
            val signedPrekey = ECKeyPair.generate().publicKey.serialize()
            val kyberPrekey = KEMKeyPair.generate(KEMKeyType.KYBER_1024).publicKey.serialize()
            Invite(
                onionHost = "b".repeat(56) + ".onion",
                deviceId = id,
                registrationId = 77,
                deviceAuthKey = Ed25519.publicKey(seed),
                identityKey = identity.publicKey.serialize(),
                signedPrekey = Invite.SignedKey(1, signedPrekey, identity.privateKey.calculateSignature(signedPrekey)),
                kyberPrekey = Invite.SignedKey(2, kyberPrekey, identity.privateKey.calculateSignature(kyberPrekey)),
            ).sign(seed)
        }
    }

    private val asker = Phone()
    private val shower = Phone()

    @Test
    fun aRequestToThisPhoneFromTheScannerIsTaken() {
        val body = PairRequest.body(shower.id, asker.signed, "Sunny")
        val invite = PairRequest.parse(body, asker.id.toString(), shower.id)
        assertNotNull(invite)
        assertEquals(asker.id, invite!!.deviceId)
        // The key the transport then checks the request's signature with is the asker's own.
        assertArrayEquals(Ed25519.publicKey(asker.seed), invite.deviceAuthKey)
        assertTrue("an invite fits", body.size <= PairRequest.MAX_BODY)
    }

    @Test
    fun theRequestIsSignedByTheKeyItCarries() {
        val body = PairRequest.body(shower.id, asker.signed, "Sunny")
        val key = PairRequest.parse(body, asker.id.toString(), shower.id)!!.deviceAuthKey
        val time = System.currentTimeMillis()
        val nonce = PeerAuth.newNonce()
        val signature = PeerAuth.sign(asker.seed, asker.id.toString(), time, nonce, "POST", PeerAuth.PAIR_PATH, body)
        assertTrue(PeerAuth.verify(key, signature, asker.id.toString(), time, nonce, "POST", PeerAuth.PAIR_PATH, body))
        // Someone else signing the asker's request is turned away.
        val impostor = Ed25519.generateSeed()
        val forged = PeerAuth.sign(impostor, asker.id.toString(), time, nonce, "POST", PeerAuth.PAIR_PATH, body)
        assertFalse(PeerAuth.verify(key, forged, asker.id.toString(), time, nonce, "POST", PeerAuth.PAIR_PATH, body))
    }

    @Test
    fun aRequestForAnotherPhoneIsRefused() {
        // Only someone who scanned this phone's code knows its device id.
        val body = PairRequest.body(UUID.randomUUID(), asker.signed, null)
        assertNull(PairRequest.parse(body, asker.id.toString(), shower.id))
    }

    @Test
    fun aRequestCarryingSomeoneElsesCodeIsRefused() {
        val other = Phone()
        val body = PairRequest.body(shower.id, other.signed, null)
        assertNull("the sender isn't the phone in the invite", PairRequest.parse(body, asker.id.toString(), shower.id))
        assertNull("a phone can't pair with itself", PairRequest.parse(PairRequest.body(shower.id, shower.signed, null), shower.id.toString(), shower.id))
    }

    @Test
    fun aTamperedOrMalformedRequestIsRefused() {
        val tampered = asker.signed.copyOf().also { it[200] = (it[200].toInt() xor 1).toByte() }
        assertNull(PairRequest.parse(PairRequest.body(shower.id, tampered, null), asker.id.toString(), shower.id))
        assertNull(PairRequest.parse("not json".encodeToByteArray(), asker.id.toString(), shower.id))
        assertNull(PairRequest.parse(JSONObject().put("to", shower.id.toString()).toString().encodeToByteArray(), asker.id.toString(), shower.id))
        assertNull(PairRequest.parse(ByteArray(PairRequest.MAX_BODY + 1) { 'a'.code.toByte() }, asker.id.toString(), shower.id))
    }

    @Test
    fun answersAndWaitingAreToldApart() {
        assertEquals(true, PairRequest.parseAnswer(PairRequest.answer(true, "Kiwi")))
        assertEquals(false, PairRequest.parseAnswer(PairRequest.answer(false, null)))
        val waiting = PairRequest.waiting(shower.signed, "Kiwi")
        assertNull("waiting isn't an answer", PairRequest.parseAnswer(waiting))
        assertTrue(PairRequest.isWaiting(waiting))
        assertFalse(PairRequest.isWaiting(PairRequest.answer(true, null)))
        assertNull(PairRequest.parseAnswer("{}".encodeToByteArray()))
        assertNull(PairRequest.parseAnswer("junk".encodeToByteArray()))
    }

    @Test
    fun theReplyCarriesTheirInviteAndBothSidesCarryNames() {
        val waiting = PairRequest.waiting(shower.signed, "Kiwi")
        assertArrayEquals(shower.signed, PairRequest.inviteIn(waiting))
        assertEquals("Kiwi", PairRequest.nameIn(waiting))
        assertEquals("Sunny", PairRequest.nameIn(PairRequest.body(shower.id, asker.signed, "Sunny")))
        assertArrayEquals(shower.signed, PairRequest.inviteIn(PairRequest.answer(true, "Kiwi", shower.signed)))
        assertNull(PairRequest.nameIn(PairRequest.answer(true, null)))
        assertNull(PairRequest.inviteIn(PairRequest.answer(true, null)))
    }

    @Test
    fun namesAreTidied() {
        assertEquals("Kiwi", PairRequest.cleanName("  Kiwi \n"))
        assertEquals("Kiwi Bear", PairRequest.cleanName("Kiwi   Bear"))
        assertNull(PairRequest.cleanName("   "))
        assertNull(PairRequest.cleanName(null))
        // Text-direction overrides could make one name look like another; emoji joiners stay.
        assertEquals("Kiwi", PairRequest.cleanName("‮Kiwi‬"))
        val couple = "👩‍❤️‍👨"
        assertEquals(couple, PairRequest.cleanName(couple))
        assertEquals(PairRequest.MAX_NAME, PairRequest.cleanName("a".repeat(80))!!.length)
        // Cut by characters, never through one.
        val cut = PairRequest.cleanName("💖".repeat(40))!!
        assertEquals(PairRequest.MAX_NAME, cut.codePointCount(0, cut.length))
    }

    @Test
    fun theShortCodeRoundTripsAndChecksTheInvite() {
        val invite = Invite.parse(shower.signed)
        val code = PairCode.of(invite, shower.signed)
        val text = code.encode()
        assertTrue("short enough for a small QR code (${text.length} characters)", text.length < 160)
        val read = PairCode.decode(text)!!
        assertEquals(invite.onionHost, read.onionHost)
        assertEquals(shower.id, read.deviceId)
        assertTrue("their real invite matches", read.matches(shower.signed))
        assertFalse("anyone else's doesn't", read.matches(asker.signed))
        val tampered = shower.signed.copyOf().also { it[300] = (it[300].toInt() xor 1).toByte() }
        assertFalse("nor a changed one", read.matches(tampered))
        // A long, older code isn't a short one; nor is junk.
        assertNull(PairCode.decode(Base64.getUrlEncoder().withoutPadding().encodeToString(shower.signed)))
        assertNull(PairCode.decode("hello"))
        assertNull(PairCode.decode(text.dropLast(4)))
    }
}
