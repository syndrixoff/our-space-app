package app.pocketcalc.pairing

import app.pocketcalc.crypto.Ed25519
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType

class InviteTest {
    private val seed = Ed25519.generateSeed()
    private val identity = IdentityKeyPair.generate()

    private fun invite(signedBy: IdentityKeyPair = identity): Invite {
        val signedPrekey = ECKeyPair.generate().publicKey.serialize()
        val kyberPrekey = KEMKeyPair.generate(KEMKeyType.KYBER_1024).publicKey.serialize()
        return Invite(
            onionHost = "a".repeat(56) + ".onion",
            deviceId = UUID.randomUUID(),
            registrationId = 1234,
            deviceAuthKey = Ed25519.publicKey(seed),
            identityKey = identity.publicKey.serialize(),
            signedPrekey = Invite.SignedKey(1, signedPrekey, signedBy.privateKey.calculateSignature(signedPrekey)),
            kyberPrekey = Invite.SignedKey(2, kyberPrekey, signedBy.privateKey.calculateSignature(kyberPrekey)),
        )
    }

    @Test
    fun signedInviteRoundTrips() {
        val original = invite()
        val parsed = Invite.parse(original.sign(seed))
        assertEquals(original.onionHost, parsed.onionHost)
        assertEquals(original.deviceId, parsed.deviceId)
        assertEquals(original.registrationId, parsed.registrationId)
        assertArrayEquals(original.identityKey, parsed.identityKey)
        assertArrayEquals(original.kyberPrekey.publicKey, parsed.kyberPrekey.publicKey)
        assertArrayEquals(original.body(), parsed.body())
    }

    @Test
    fun fitsInOneBinaryQrCode() {
        // Byte-mode QR at error-correction level L holds at most 2953 bytes.
        assertTrue(Invite.SIGNED_SIZE <= 2953)
        assertEquals(Invite.SIGNED_SIZE, invite().sign(seed).size)
    }

    @Test
    fun rejectsAnyTamperedByte() {
        val signed = invite().sign(seed)
        for (index in listOf(0, 10, 100, 500, 1500, signed.size - 1)) {
            val tampered = signed.copyOf().also { it[index] = (it[index].toInt() xor 1).toByte() }
            assertThrows(Exception::class.java) { Invite.parse(tampered) }
        }
        assertThrows(Exception::class.java) { Invite.parse(signed.copyOf(signed.size - 1)) }
    }

    @Test
    fun rejectsPrekeysNotSignedByTheIdentity() {
        val forged = invite(signedBy = IdentityKeyPair.generate()).sign(seed)
        assertThrows(SecurityException::class.java) { Invite.parse(forged) }
    }

    @Test
    fun refusesToSignWithTheWrongSeed() {
        assertThrows(IllegalArgumentException::class.java) { invite().sign(Ed25519.generateSeed()) }
    }
}
