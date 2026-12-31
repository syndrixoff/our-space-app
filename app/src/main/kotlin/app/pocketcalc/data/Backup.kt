package app.pocketcalc.data

import android.content.ContentValues
import android.database.Cursor
import app.pocketcalc.crypto.Argon2Cost
import app.pocketcalc.crypto.Crypto
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import net.zetetic.database.sqlcipher.SQLiteDatabase

/**
 * A backup of your history, to keep anywhere (Google Drive, a USB stick, a laptop): messages, photos and voice notes,
 * the pet's memory and what you shared. Opening it needs this app, your passphrase and your secret code; to anyone
 * else it's random bytes, with nothing in it (not even a header) saying what it is.
 *
 * It has no keys in it: no Signal identity or sessions, no pairing, no onion address. A restored copy of those could
 * clash with your partner's phone, so on a new phone you pair again, then restore the history into it.
 *
 * The file: a 16-byte salt, then an SQLCipher database (AES-256, every page authenticated) whose key comes from the
 * passphrase and code through Argon2id. Unlike the vault, no key from the phone's chip is in it (that would die with
 * the phone), so the passphrase alone holds it shut: it's stretched harder than the vault's.
 */
object Backup {
    /** What a restore added. */
    data class Restored(val messages: Int, val media: Int)

    /** Tables of history. Everything else (keys, sessions, the outbox, live places, map tiles) stays on the phone. */
    private val TABLES = listOf("messages", "attachments", "pet_events", "shared", "meta")

    /** The small values that are history too: the pet's memory and nicknames, and what you call each other. */
    private const val META_KEPT = "key LIKE 'pet\\_%' ESCAPE '\\' OR key IN ('my_name', 'contact_name', 'partner_name')"

    /** When this phone last saved one. */
    const val LAST = "backup_at"

    private val COST = Argon2Cost(memoryKiB = 65_536, iterations = 6, parallelism = 1)
    private const val SALT_SIZE = 16
    private const val VERSION = "1"

    /** One is being made or restored: the app doesn't lock for lying still meanwhile. */
    @Volatile var running = false
        private set

    /** Writes a backup of [store] to [out]. [work] is a private folder for the file while it's made. Slow. */
    fun write(store: MessageStore, out: OutputStream, work: File, passphrase: String, code: String) {
        val salt = Crypto.random(SALT_SIZE)
        val key = keyFor(passphrase, code, salt)
        val file = File(work, "backup.part").apply { delete() }
        running = true
        try {
            val backup = open(file, key)
            try {
                val main = store.db
                backup.beginTransaction()
                try {
                    backup.execSQL("CREATE TABLE info(key TEXT PRIMARY KEY, value TEXT NOT NULL)")
                    backup.insert("info", null, ContentValues().apply { put("key", "version"); put("value", VERSION) })
                    for (table in TABLES) {
                        val create = main.rawQuery("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = ?", arrayOf(table))
                            .use { if (it.moveToFirst()) it.getString(0) else null } ?: continue
                        backup.execSQL(create)
                        main.rawQuery("SELECT * FROM $table" + if (table == "meta") " WHERE $META_KEPT" else "", arrayOf<String>()).use { rows ->
                            while (rows.moveToNext()) backup.insert(table, null, values(rows, rows.columnNames.toSet()))
                        }
                    }
                    backup.setTransactionSuccessful()
                } finally {
                    backup.endTransaction()
                }
            } finally {
                backup.close()
            }
            out.write(salt)
            file.inputStream().use { it.copyTo(out) }
            out.flush()
        } finally {
            running = false
            Crypto.wipe(key)
            file.delete()
            File(file.path + "-journal").delete()
        }
    }

    /**
     * Adds the history in a backup to [store], keeping what's there: a message or photo it already has isn't added
     * twice. The pet's memory and your names are taken from the backup. Null if the passphrase and code don't open it
     * (or it isn't a backup). Slow.
     */
    fun restore(store: MessageStore, input: InputStream, work: File, passphrase: String, code: String): Restored? {
        val salt = ByteArray(SALT_SIZE)
        if (runCatching { DataInputStream(input).readFully(salt) }.isFailure) return null
        val file = File(work, "restore.part").apply { delete() }
        val key = keyFor(passphrase, code, salt)
        running = true
        try {
            file.outputStream().use { input.copyTo(it) }
            val backup = runCatching { open(file, key).also { check(version(it) == VERSION) } }.getOrNull() ?: return null
            try {
                // Every page is checked before anything is taken from it: a damaged copy adds nothing, not a part.
                if (!whole(backup)) return null
                return merge(backup, store.db)
            } finally {
                backup.close()
            }
        } finally {
            running = false
            Crypto.wipe(key)
            file.delete()
            File(file.path + "-journal").delete()
        }
    }

    private fun merge(backup: SQLiteDatabase, main: SQLiteDatabase): Restored {
        var messages = 0
        var media = 0
        main.beginTransaction()
        try {
            for (table in TABLES) {
                val theirs = columns(backup, table)
                // Only what both know: a backup from an older or newer app still restores what it can. Messages get
                // new row ids here; everything else is known by its own id.
                val shared = (theirs intersect columns(main, table)) - if (table == "messages") setOf("id") else emptySet()
                if (shared.isEmpty()) continue
                val where = if (table == "meta") " WHERE $META_KEPT" else ""
                backup.rawQuery("SELECT * FROM $table$where", arrayOf<String>()).use { rows ->
                    while (rows.moveToNext()) {
                        val row = values(rows, shared)
                        // Waiting to send on the old phone: it has no outbox here, so it's history now.
                        if (table == "messages" && row.getAsString("status") == "queued") row.putNull("status")
                        // The pet's memory and your names come back as they were; history is only ever added to.
                        val conflict = if (table == "meta") SQLiteDatabase.CONFLICT_REPLACE else SQLiteDatabase.CONFLICT_IGNORE
                        val added = main.insertWithOnConflict(table, null, row, conflict) != -1L
                        if (added && table == "messages") messages++
                        if (added && table == "attachments") media++
                    }
                }
            }
            main.setTransactionSuccessful()
        } finally {
            main.endTransaction()
        }
        return Restored(messages, media)
    }

    private fun keyFor(passphrase: String, code: String, salt: ByteArray): ByteArray {
        val secret = (Vault.normalize(passphrase) + "\n" + code).encodeToByteArray()
        val stretched = Crypto.argon2id(secret, salt, COST)
        try {
            return Crypto.hkdf(stretched, salt, "pc-backup-v1")
        } finally {
            Crypto.wipe(secret, stretched)
        }
    }

    // A wrong key reads as a corrupt file: throw, never SQLCipher's default of deleting it.
    private fun open(file: File, key: ByteArray): SQLiteDatabase {
        val raw = MessageStore.sqlCipherRawKey(key)
        try {
            return SQLiteDatabase.openOrCreateDatabase(file, raw, null, { _, corruption -> throw corruption }, null)
        } finally {
            Crypto.wipe(raw)
        }
    }

    /** True if every page is as it was written. SQLCipher lists the bad ones; none means whole. */
    private fun whole(db: SQLiteDatabase): Boolean =
        db.rawQuery("PRAGMA cipher_integrity_check", arrayOf<String>()).use { !it.moveToFirst() }

    private fun version(db: SQLiteDatabase): String? =
        db.rawQuery("SELECT value FROM info WHERE key = 'version'", arrayOf<String>()).use { if (it.moveToFirst()) it.getString(0) else null }

    private fun columns(db: SQLiteDatabase, table: String): Set<String> =
        db.rawQuery("PRAGMA table_info($table)", arrayOf<String>()).use { c ->
            buildSet { while (c.moveToNext()) add(c.getString(c.getColumnIndexOrThrow("name"))) }
        }

    private fun values(row: Cursor, keep: Set<String>): ContentValues = ContentValues().apply {
        for (i in 0 until row.columnCount) {
            val name = row.getColumnName(i)
            if (name !in keep) continue
            when (row.getType(i)) {
                Cursor.FIELD_TYPE_NULL -> putNull(name)
                Cursor.FIELD_TYPE_INTEGER -> put(name, row.getLong(i))
                Cursor.FIELD_TYPE_FLOAT -> put(name, row.getDouble(i))
                Cursor.FIELD_TYPE_BLOB -> put(name, row.getBlob(i))
                else -> put(name, row.getString(i))
            }
        }
    }
}
