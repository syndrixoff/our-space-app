package app.pocketcalc.transport

import app.pocketcalc.crypto.Crypto
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Every request nonce seen in the last [PeerAuth.NONCE_RETENTION_MS], so a captured request can't
 * be replayed, even across app restarts (Crypto Pigeon's journal). Only digests of sender:nonce and
 * expiry times are written, never message content. Each record: expiry (8) | SHA-256 digest (32).
 */
class NonceJournal(private val file: File, now: Long) {
    private val seen = HashMap<String, Long>()
    private var records = 0

    init {
        RandomAccessFile(file, "rw").use { journal ->
            val length = journal.length()
            if (length > MAX_ENTRIES.toLong() * RECORD) throw IOException("nonce journal too large")
            records = (length / RECORD).toInt()
            if (length % RECORD != 0L) journal.setLength(records.toLong() * RECORD) // drop a torn last write
            repeat(records) {
                val expiry = journal.readLong()
                val digest = ByteArray(32).also(journal::readFully)
                if (expiry >= now) seen.merge(hex(digest), expiry) { a, b -> maxOf(a, b) }
            }
        }
        if (records != seen.size) compact(now)
    }

    /** True the first time this sender's nonce is seen inside the clock window; false for any repeat. */
    @Synchronized
    fun claim(sender: String, nonce: String, time: Long, now: Long): Boolean {
        if (!PeerAuth.inWindow(now, time)) return false
        val digest = digest(sender, nonce)
        val expiry = seen[digest]
        if (expiry != null && expiry >= now) return false
        append(digest, now + PeerAuth.NONCE_RETENTION_MS, now)
        return true
    }

    @Synchronized
    fun prune(now: Long) {
        if (seen.values.any { it < now }) compact(now)
    }

    private fun append(digest: String, expires: Long, now: Long) {
        if (records >= seen.size + 256 || records >= MAX_ENTRIES) compact(now)
        if (records >= MAX_ENTRIES) throw IOException("nonce journal full")
        RandomAccessFile(file, "rw").use { journal ->
            journal.seek(records.toLong() * RECORD)
            journal.writeLong(expires)
            journal.write(unhex(digest))
            journal.fd.sync()
        }
        seen[digest] = expires
        records++
    }

    private fun compact(now: Long) {
        seen.values.removeIf { it < now }
        val staged = File.createTempFile("nonces-", ".tmp", file.parentFile)
        try {
            FileOutputStream(staged).use { disk ->
                DataOutputStream(BufferedOutputStream(disk)).run {
                    for ((digest, expiry) in seen) {
                        writeLong(expiry)
                        write(unhex(digest))
                    }
                    flush()
                }
                disk.fd.sync()
            }
            Files.move(staged.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            records = seen.size
        } finally {
            staged.delete()
        }
    }

    private companion object {
        const val RECORD = 40
        const val MAX_ENTRIES = 65_536

        fun digest(sender: String, nonce: String) = hex(Crypto.sha256("$sender:$nonce".encodeToByteArray()))
        fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
        fun unhex(text: String) = ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}
