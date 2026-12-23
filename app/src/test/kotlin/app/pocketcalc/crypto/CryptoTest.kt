package app.pocketcalc.crypto

import javax.crypto.AEADBadTagException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CryptoTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    @Test
    fun hkdfMatchesRfc5869FirstBlock() {
        // RFC 5869 test case 1; we use only the first 32 bytes of OKM.
        val okm = Crypto.hkdf(hex("0b".repeat(22)), hex("000102030405060708090a0b0c"), hex("f0f1f2f3f4f5f6f7f8f9"))
        assertArrayEquals(hex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf"), okm)
    }

    @Test
    fun hkdfSeparatesContexts() {
        val root = Crypto.random(32)
        val salt = Crypto.random(32)
        assertFalse(Crypto.hkdf(root, salt, "a").contentEquals(Crypto.hkdf(root, salt, "b")))
    }

    @Test
    fun sealRoundTripsAndRejectsWrongKeyAadOrTampering() {
        val key = Crypto.random(32)
        val sealed = Crypto.seal("hello".encodeToByteArray(), key, "msg")
        assertEquals("hello", Crypto.open(sealed, key, "msg").decodeToString())
        assertEquals("hello", Crypto.open(Sealed.fromBytes(sealed.toBytes()), key, "msg").decodeToString())

        assertThrows(AEADBadTagException::class.java) { Crypto.open(sealed, Crypto.random(32), "msg") }
        assertThrows(AEADBadTagException::class.java) { Crypto.open(sealed, key, "other") }
        val tampered = sealed.ciphertext.copyOf().also { it[0] = (it[0] + 1).toByte() }
        assertThrows(AEADBadTagException::class.java) { Crypto.open(Sealed(sealed.nonce, tampered), key, "msg") }
    }

    @Test
    fun sealUsesFreshNonces() {
        val key = Crypto.random(32)
        assertFalse(Crypto.seal(ByteArray(1), key, "x").nonce.contentEquals(Crypto.seal(ByteArray(1), key, "x").nonce))
    }

    @Test
    fun ed25519MatchesRfc8032TestVector1() {
        val seed = hex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")
        val publicKey = Ed25519.publicKey(seed)
        assertArrayEquals(hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"), publicKey)
        val signature = Ed25519.sign(seed, ByteArray(0))
        assertArrayEquals(
            hex("e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b"),
            signature,
        )
        assertTrue(Ed25519.verify(publicKey, ByteArray(0), signature))
        assertFalse(Ed25519.verify(publicKey, byteArrayOf(1), signature))
    }

    @Test
    fun argon2idIsDeterministicAndSaltBound() {
        val cheap = Argon2Cost(memoryKiB = 8_192, iterations = 1)
        val salt = ByteArray(16) { it.toByte() }
        val a = Crypto.argon2id("passphrase".encodeToByteArray(), salt, cheap)
        assertArrayEquals(a, Crypto.argon2id("passphrase".encodeToByteArray(), salt, cheap))
        assertFalse(a.contentEquals(Crypto.argon2id("passphrase".encodeToByteArray(), ByteArray(16), cheap)))
        assertFalse(a.contentEquals(Crypto.argon2id("Passphrase".encodeToByteArray(), salt, cheap)))
    }

    @Test
    fun envelopePaddingHidesExactLengthAndRoundTrips() {
        for (size in listOf(0, 1, 250, 251, 252, 1000)) {
            val payload = Crypto.random(size)
            val framed = EnvelopePadding.encode(payload)
            assertEquals(0, framed.size % 256)
            assertArrayEquals(payload, EnvelopePadding.decode(framed))
        }
        assertEquals(EnvelopePadding.encode(ByteArray(10)).size, EnvelopePadding.encode(ByteArray(200)).size)
    }

    @Test
    fun envelopePaddingRejectsMalformedFrames() {
        val framed = EnvelopePadding.encode("hi".encodeToByteArray())
        assertThrows(IllegalArgumentException::class.java) { EnvelopePadding.decode(framed.copyOf().also { it[0] = 2 }) }
        assertThrows(IllegalArgumentException::class.java) { EnvelopePadding.decode(framed.copyOf().also { it[255] = 1 }) }
        assertThrows(IllegalArgumentException::class.java) { EnvelopePadding.decode(framed.copyOf(128)) }
    }
}
