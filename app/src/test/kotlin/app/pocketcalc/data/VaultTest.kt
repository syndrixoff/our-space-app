package app.pocketcalc.data

import app.pocketcalc.crypto.Argon2Cost
import app.pocketcalc.crypto.Crypto
import app.pocketcalc.crypto.Sealed
import app.pocketcalc.crypto.Sealer
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultTest {
    /** Stands in for the phone's Keystore key: a software AES key per simulated "phone". */
    private class SoftwareSealer(private val key: ByteArray = Crypto.random(32)) : Sealer {
        override fun seal(plaintext: ByteArray, aad: String) = Crypto.seal(plaintext, key, aad).toBytes()
        override fun open(bytes: ByteArray, aad: String) = Crypto.open(Sealed.fromBytes(bytes), key, aad)
    }

    // Cheap Argon2 so the tests run fast; the app uses the 64 MiB default.
    private val cheap = Argon2Cost(memoryKiB = 8_192, iterations = 1)
    private val dir: File = Files.createTempDirectory("vault").toFile()
    private val phone = SoftwareSealer()
    private fun vault(sealer: Sealer = phone) = Vault(File(dir, "v.bin"), sealer, cheap)

    @Test
    fun rightPassphraseOpensWrongOneDoesNot() {
        val key = vault().create("kadal karai sunset")
        assertArrayEquals(key, vault().unlock("kadal karai sunset"))
        assertNull(vault().unlock("kadal karai sunrise"))
        assertNull(vault().unlock(""))
    }

    @Test
    fun migrationKeepsTheExistingDatabaseKey() {
        val existing = Crypto.random(32)
        assertArrayEquals(existing, vault().create("our first trip", existing))
        assertArrayEquals(existing, vault().unlock("our first trip"))
    }

    @Test
    fun changingThePassphraseKeepsTheDataKey() {
        val key = vault().create("old passphrase here")
        assertTrue(vault().changePassphrase("old passphrase here", "new passphrase here"))
        assertNull(vault().unlock("old passphrase here"))
        assertArrayEquals(key, vault().unlock("new passphrase here"))
        assertTrue(!vault().changePassphrase("wrong", "another passphrase"))
    }

    @Test
    fun tamilTypedByDifferentKeyboardsUnlocksTheSameVault() {
        // "கொஞ்சம் காதல்": the vowel sign ொ can arrive as one code point (U+0BCA) or as two (U+0BC6 U+0BBE).
        val composed = "கொஞ்சம் காதல்"
        val decomposed = "கொஞ்சம் காதல்"
        val key = vault().create(decomposed)
        assertArrayEquals(key, vault().unlock(composed))
    }

    @Test
    fun theFileIsUselessOnAnotherPhone() {
        vault().create("kadal karai sunset")
        // Another phone's Keystore can't open the outer seal, so it fails outright rather than looking like a wrong passphrase.
        assertThrows(Exception::class.java) { vault(SoftwareSealer()).unlock("kadal karai sunset") }
    }

    @Test
    fun tamperingIsDetected() {
        vault().create("kadal karai sunset")
        val file = File(dir, "v.bin")
        file.writeBytes(file.readBytes().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() })
        assertThrows(Exception::class.java) { vault().unlock("kadal karai sunset") }
    }

    @Test
    fun weakPassphrasesAreRejected() {
        assertNotNull(Vault.problem("short"))
        assertNotNull(Vault.problem("elevenchars"))
        assertEquals(listOf(0, 1, 2, 3, 4), listOf("", "short", "kadal karai s", "kadal karai sunset", "our password is a purple giraffe").map(Vault::strength))
        assertNotNull(Vault.problem("aaaaaaaaaaaaaaaa"))
        assertNotNull(Vault.problem("sunsetsunsetsunset"))
        assertNotNull(Vault.problem("Password 123456"))
        assertNotNull(Vault.problem("I love you 1234"))
        assertNull(Vault.problem("our password is a purple giraffe"))
        assertNotNull(Vault.problem("1234567890"))
        assertNotNull(Vault.problem("        "))
        assertNull(Vault.problem("kadal karai sunset"))
        assertNull(Vault.problem("கொஞ்சம் காதல் நிறைய"))
    }
}
