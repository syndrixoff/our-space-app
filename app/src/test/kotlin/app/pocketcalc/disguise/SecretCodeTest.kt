package app.pocketcalc.disguise

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SecretCodeTest {
    private class MemoryStore : DigestStore {
        var value: ByteArray? = null
        override fun read() = value
        override fun write(digest: ByteArray) { value = digest }
        override fun clear() { value = null }
    }

    private fun hmac(key: ByteArray): (ByteArray) -> ByteArray = { message ->
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(message) }
    }

    @Test
    fun matchesOnlyTheChosenCode() {
        val store = MemoryStore()
        val code = SecretCode(store, hmac(ByteArray(32) { 7 }))
        assertFalse(code.isSet)
        assertFalse(code.matches("482913"))

        code.set("482913")
        assertTrue(code.isSet)
        assertTrue(code.matches("482913"))
        assertFalse(code.matches("482914"))
        assertFalse(code.matches("4829130"))
    }

    @Test
    fun storesOnlyAKeyedDigest() {
        val store = MemoryStore()
        SecretCode(store, hmac(ByteArray(32) { 7 })).set("482913")
        assertFalse(String(store.value!!, Charsets.ISO_8859_1).contains("482913"))
        // Same code under a different device key yields a different digest.
        assertFalse(SecretCode(store, hmac(ByteArray(32) { 8 })).matches("482913"))
    }

    @Test
    fun rejectsCodesThatAreTooShortLongOrNotDigits() {
        // The start code still opens for anyone who chose it before, but can't be chosen now.
        assertTrue(SecretCode.isValid(SecretCode.START) && !SecretCode.canChoose(SecretCode.START) && SecretCode.canChoose("482913"))
        assertFalse(SecretCode.isValid("12345"))
        assertFalse(SecretCode.isValid("1234567890123"))
        assertFalse(SecretCode.isValid("12a456"))
        assertTrue(SecretCode.isValid("123456"))
        assertThrows(IllegalArgumentException::class.java) { SecretCode(MemoryStore(), hmac(ByteArray(32))).set("123") }
    }
}
