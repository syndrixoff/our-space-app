package app.pocketcalc.data

import app.pocketcalc.crypto.Argon2Cost
import app.pocketcalc.crypto.Crypto
import app.pocketcalc.crypto.Sealed
import app.pocketcalc.crypto.Sealer
import java.io.File
import java.nio.ByteBuffer
import java.text.Normalizer
import javax.crypto.AEADBadTagException

/**
 * Guards the 256-bit data key that encrypts the message database, as in Crypto Pigeon's
 * device-sealed vault. Opening it needs both of:
 *
 *  - the passphrase: Argon2id (64 MiB, 3 passes) then HKDF gives the key that wraps the data key;
 *  - this phone: the whole file is sealed again by a non-exportable Keystore key ([device]).
 *
 * So a copy of the file is useless off the phone, and the phone alone is useless without the
 * passphrase. File layout before device sealing:
 * `version | Argon2 memory, iterations, parallelism (3 × i32) | salt (16) | wrapped data key (60)`.
 */
class Vault(private val file: File, private val device: Sealer, private val cost: Argon2Cost = Argon2Cost()) {
    val exists: Boolean get() = file.exists()

    /** Creates the vault around [dataKey] (a fresh one unless migrating an existing database) and returns it. */
    fun create(passphrase: String, dataKey: ByteArray = Crypto.random(32)): ByteArray {
        require(dataKey.size == 32) { "data key must be 32 bytes" }
        check(!exists) { "vault already exists" }
        write(passphrase, dataKey, cost)
        return dataKey.copyOf()
    }

    /** The data key, or null if [passphrase] is wrong. Throws if the file can't be opened on this phone at all. */
    fun unlock(passphrase: String): ByteArray? {
        val inner = device.open(file.readBytes(), FILE_AAD)
        val buffer = ByteBuffer.wrap(inner)
        require(buffer.get() == VERSION) { "unsupported vault version" }
        val stored = Argon2Cost(buffer.int, buffer.int, buffer.int)
        val salt = ByteArray(SALT_SIZE).also { buffer.get(it) }
        val wrapped = ByteArray(buffer.remaining()).also { buffer.get(it) }
        val kek = keyFor(passphrase, salt, stored)
        return try {
            Crypto.open(Sealed.fromBytes(wrapped), kek, KEY_AAD)
        } catch (wrongPassphrase: AEADBadTagException) {
            null
        } finally {
            Crypto.wipe(kek)
        }
    }

    /** Re-wraps the same data key under [new]; the database itself is untouched. False if [old] is wrong. */
    fun changePassphrase(old: String, new: String): Boolean {
        val dataKey = unlock(old) ?: return false
        try {
            write(new, dataKey, cost)
        } finally {
            Crypto.wipe(dataKey)
        }
        return true
    }

    private fun write(passphrase: String, dataKey: ByteArray, cost: Argon2Cost) {
        val salt = Crypto.random(SALT_SIZE)
        val kek = keyFor(passphrase, salt, cost)
        val wrapped = try {
            Crypto.seal(dataKey, kek, KEY_AAD).toBytes()
        } finally {
            Crypto.wipe(kek)
        }
        val inner = ByteBuffer.allocate(1 + 12 + SALT_SIZE + wrapped.size)
            .put(VERSION).putInt(cost.memoryKiB).putInt(cost.iterations).putInt(cost.parallelism)
            .put(salt).put(wrapped)
            .array()
        writeAtomically(file, device.seal(inner, FILE_AAD))
    }

    private fun keyFor(passphrase: String, salt: ByteArray, cost: Argon2Cost): ByteArray {
        val secret = normalize(passphrase).encodeToByteArray()
        val stretched = Crypto.argon2id(secret, salt, cost)
        try {
            return Crypto.hkdf(stretched, salt, "pc-vault-kek-v1")
        } finally {
            Crypto.wipe(secret, stretched)
        }
    }

    companion object {
        private const val VERSION: Byte = 1
        private const val SALT_SIZE = 16
        private const val KEY_AAD = "pc-vault-key-v1"
        private const val FILE_AAD = "pc-vault-file-v1"
        /** Asked of new passphrases only: an older, shorter one still opens its vault. */
        const val MIN_PASSPHRASE = 12
        private const val MIN_DIFFERENT = 6

        /** What people try first, as it reads without spaces, signs and capitals. */
        private val COMMON = listOf("password", "passphrase", "qwerty", "asdfgh", "zxcvbn", "abcdef", "iloveyou", "letmein", "welcome", "ourspace", "123456", "654321")

        /**
         * Keyboards can type the same Tamil (or accented) text as different code-point sequences;
         * normalising means the passphrase works whichever keyboard typed it.
         */
        fun normalize(passphrase: String): String = Normalizer.normalize(passphrase, Normalizer.Form.NFC)

        /** Why [passphrase] can't be used, or null if it's fine. */
        fun problem(passphrase: String): String? {
            val normal = normalize(passphrase)
            val length = normal.codePointCount(0, normal.length)
            val plain = normal.lowercase().filter { it.isLetterOrDigit() }
            // What is left once the usual words are taken out has to be worth something by itself.
            val own = COMMON.fold(plain) { left, word -> left.replace(word, "") }
            return when {
                length < MIN_PASSPHRASE -> "Use at least $MIN_PASSPHRASE characters."
                passphrase.all { it.isDigit() } -> "Use letters or words, not only numbers."
                passphrase.isBlank() -> "Use letters or words."
                normal.codePoints().distinct().count() < MIN_DIFFERENT || isRepeated(plain) -> "That repeats too much. Try a few different words."
                own.length < plain.length && own.length < MIN_DIFFERENT -> "That's one of the first things someone would try."
                else -> null
            }
        }

        /** For the hearts shown while one is chosen: 0 nothing yet, 1 not enough, 2 usable, 3 good, 4 very good. */
        fun strength(passphrase: String): Int {
            if (passphrase.isEmpty()) return 0
            if (problem(passphrase) != null) return 1
            val length = normalize(passphrase).let { it.codePointCount(0, it.length) }
            val words = passphrase.trim().split(Regex("\\s+")).size
            return if (length >= 20 && words >= 4 || length >= 28) 4 else if (length >= 16) 3 else 2
        }

        /** The same few letters over and over ("abcdabcdabcd"). */
        private fun isRepeated(text: String): Boolean =
            (1..text.length / 2).any { size -> text.length % size == 0 && text.chunked(size).distinct().size == 1 }
    }
}
