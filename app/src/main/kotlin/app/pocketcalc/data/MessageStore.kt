package app.pocketcalc.data

import android.content.ContentValues
import android.content.Context
import app.pocketcalc.crypto.Crypto
import app.pocketcalc.crypto.DeviceKey
import app.pocketcalc.importing.ParsedChat
import java.io.File
import net.zetetic.database.sqlcipher.SQLiteDatabase

/**
 * A message as the chat screen shows it. [status] is null for imported history; for live messages
 * it is `queued`, `sent` or `delivered` (ours) or `received` (theirs).
 */
data class StoredMessage(
    val id: Long,
    val sentAt: Long,
    val fromMe: Boolean,
    val text: String,
    val media: Boolean,
    val source: String?,
    val status: String? = null,
    /** The full text is longer than [text], which was cut to [MessageStore.SHOWN_CHARS] when loaded. */
    val shortened: Boolean = false,
    /** The id both phones know a chat message by; null for imported history. */
    val uid: String? = null,
    /** "voice" or "photo" for media messages (their bytes are in the attachments table); null for text. */
    val kind: String? = null,
    /** The id of the message this one replies to. */
    val replyTo: String? = null,
    /** When a message of theirs reached this phone; null for ours, imported ones, and those from before this was kept. */
    val receivedAt: Long? = null,
)

/**
 * The conversation, in a SQLCipher database. Its 256-bit key comes from the [Vault], so the file is
 * unreadable without both this phone and the passphrase. Open it through [Session].
 */
class MessageStore private constructor(internal val db: SQLiteDatabase) {

    /**
     * Adds an imported conversation. [me] is the sender name that belongs to this phone's owner.
     * Importing the same export twice, or a newer export of the same chat, adds only what's new.
     * Returns how many messages were added.
     */
    fun import(chat: ParsedChat, me: String): Int {
        var added = 0
        db.beginTransaction()
        try {
            for (message in chat.messages) {
                val fromMe = message.sender == me
                val values = ContentValues().apply {
                    put("sent_at", message.sentAt)
                    put("from_me", if (fromMe) 1 else 0)
                    put("body", message.text)
                    put("media", if (message.media) 1 else 0)
                    put("source", chat.source.label)
                    put("fingerprint", fingerprint(chat.source.label, message.sentAt, fromMe, message.text, message.media))
                }
                if (db.insertWithOnConflict("messages", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L) added++
            }
            chat.senders.firstOrNull { it != me }?.let { setMeta("partner_name", it) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return added
    }

    /** The newest [limit] messages, oldest first. */
    fun latest(limit: Int): List<StoredMessage> = query("SELECT $COLUMNS FROM messages ORDER BY sent_at DESC, id DESC LIMIT ?", limit.toString())

    /** Up to [limit] messages older than [message], oldest first. */
    fun before(message: StoredMessage, limit: Int): List<StoredMessage> = query(
        "SELECT $COLUMNS FROM messages WHERE sent_at < ? OR (sent_at = ? AND id < ?) ORDER BY sent_at DESC, id DESC LIMIT ?",
        message.sentAt.toString(), message.sentAt.toString(), message.id.toString(), limit.toString(),
    )

    fun count(): Int = db.rawQuery("SELECT COUNT(*) FROM messages", arrayOf<String>()).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    fun partnerName(): String? = db.rawQuery("SELECT value FROM meta WHERE key = 'partner_name'", arrayOf<String>()).use {
        if (it.moveToFirst()) it.getString(0) else null
    }

    /** A small value kept in the encrypted database, or null if none was saved. Throws if the database can't be read. */
    fun meta(key: String): String? = db.rawQuery("SELECT value FROM meta WHERE key = ?", arrayOf(key)).use {
        if (it.moveToFirst()) it.getString(0) else null
    }

    fun setMeta(key: String, value: String) {
        db.insertWithOnConflict("meta", null, ContentValues().apply { put("key", key); put("value", value) }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun deleteMeta(key: String) {
        db.delete("meta", "key = ?", arrayOf(key))
    }

    private fun query(sql: String, vararg args: String): List<StoredMessage> = db.rawQuery(sql, args).use { cursor ->
        val id = cursor.getColumnIndexOrThrow("id")
        val sentAt = cursor.getColumnIndexOrThrow("sent_at")
        val fromMe = cursor.getColumnIndexOrThrow("from_me")
        val body = cursor.getColumnIndexOrThrow("body")
        val media = cursor.getColumnIndexOrThrow("media")
        val source = cursor.getColumnIndexOrThrow("source")
        val status = cursor.getColumnIndexOrThrow("status")
        val length = cursor.getColumnIndexOrThrow("body_length")
        val uid = cursor.getColumnIndexOrThrow("uid")
        val kind = cursor.getColumnIndexOrThrow("kind")
        val replyTo = cursor.getColumnIndexOrThrow("reply_to")
        val receivedAt = cursor.getColumnIndexOrThrow("received_at")
        buildList {
            while (cursor.moveToNext()) {
                add(
                    StoredMessage(
                        cursor.getLong(id), cursor.getLong(sentAt), cursor.getInt(fromMe) == 1, cursor.getString(body),
                        cursor.getInt(media) == 1, cursor.getString(source), cursor.getString(status),
                        shortened = cursor.getInt(length) > SHOWN_CHARS,
                        uid = cursor.getString(uid),
                        kind = cursor.getString(kind),
                        replyTo = cursor.getString(replyTo),
                        receivedAt = if (cursor.isNull(receivedAt)) null else cursor.getLong(receivedAt),
                    ),
                )
            }
        }.asReversed()
    }

    fun close() = db.close()

    companion object {
        private const val DB_FILE = "s.db"
        // Before the vault existed, the database key was sealed by the Keystore alone.
        private const val LEGACY_KEY_FILE = "s.key"
        private const val LEGACY_KEY_AAD = "pc-db-key-v1"

        init {
            System.loadLibrary("sqlcipher")
        }

        fun exists(dir: File): Boolean = File(dir, DB_FILE).exists()

        /** The closed database, whole in its one file, for a move to another phone. */
        fun whole(dir: File): File {
            check(listOf("-journal", "-wal").none { File(dir, DB_FILE + it).length() > 0 }) { "not closed properly" }
            return File(dir, DB_FILE)
        }

        /** Where a database from another phone waits until it's this phone's own ([install]). */
        fun incoming(dir: File): File = File(dir, "s.new").also { file -> for (end in listOf("", "-journal", "-wal", "-shm")) File(file.path + end).delete() }

        /**
         * Makes a database from another phone this one's: opened with [theirs], every page checked, then written again
         * under [ours], and opened once more to be sure. Throws if any of it fails. Slow.
         */
        fun adopt(file: File, theirs: ByteArray, ours: ByteArray) {
            fun open(key: ByteArray): SQLiteDatabase {
                val raw = sqlCipherRawKey(key)
                return try {
                    SQLiteDatabase.openOrCreateDatabase(file, raw, null, { _, corruption -> throw corruption }, null)
                } finally {
                    Crypto.wipe(raw)
                }
            }
            fun one(db: SQLiteDatabase, sql: String) = db.rawQuery(sql, arrayOf<String>()).use { if (it.moveToFirst()) it.getString(0) else null }
            val before = open(theirs).run {
                try {
                    check(one(this, "PRAGMA cipher_integrity_check") == null) { "damaged" }
                    // This download was tied to the other phone's security chip.
                    delete("meta", "key = 'activation'", null)
                    val count = one(this, "SELECT COUNT(*) FROM messages")
                    val raw = sqlCipherRawKey(ours)
                    try {
                        changePassword(raw)
                    } finally {
                        Crypto.wipe(raw)
                    }
                    count
                } finally {
                    close()
                }
            }
            open(ours).run {
                try {
                    check(one(this, "PRAGMA cipher_integrity_check") == null && one(this, "SELECT COUNT(*) FROM messages") == before) { "didn't come through" }
                } finally {
                    close()
                }
            }
        }

        /** Puts what [adopt] made in place, in one step. Never over a database that is there. */
        fun install(dir: File) {
            check(!exists(dir)) { "there is one already" }
            java.nio.file.Files.move(File(dir, "s.new").toPath(), File(dir, DB_FILE).toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        }

        /** The pre-vault database key, if this phone has one, so creating the vault keeps the messages. */
        fun legacyKey(dir: File): ByteArray? {
            val file = File(dir, LEGACY_KEY_FILE)
            return if (file.exists()) DeviceKey("settings-db").open(file.readBytes(), LEGACY_KEY_AAD) else null
        }

        /** Deletes the pre-vault key once the vault holds it. */
        fun forgetLegacyKey(dir: File) {
            File(dir, LEGACY_KEY_FILE).delete()
        }

        fun open(dir: File, key: ByteArray): MessageStore {
            val rawKey = sqlCipherRawKey(key)
            try {
                // Throw on corruption instead of SQLCipher's default of silently deleting the database.
                val db = SQLiteDatabase.openOrCreateDatabase(File(dir, DB_FILE), rawKey, null, { _, corruption -> throw corruption }, null)
                db.rawExecSQL("PRAGMA secure_delete=ON")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS messages(" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT, sent_at INTEGER NOT NULL, from_me INTEGER NOT NULL, " +
                        "body TEXT NOT NULL, media INTEGER NOT NULL DEFAULT 0, source TEXT, fingerprint TEXT NOT NULL UNIQUE)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS messages_by_time ON messages(sent_at, id)")
                db.execSQL("CREATE TABLE IF NOT EXISTS meta(key TEXT PRIMARY KEY, value TEXT NOT NULL)")
                migrate(db)
                // The line of what's waiting to go, without reading (and decrypting) past every waiting photo to see it.
                db.execSQL("CREATE INDEX IF NOT EXISTS outbox_line ON outbox(created_at, envelope_id, message_uid)")
                return MessageStore(db)
            } finally {
                Crypto.wipe(rawKey)
            }
        }

        internal const val SCHEMA_VERSION = 10

        /**
         * Only this much of a message's text is ever loaded for the chat. An imported history can
         * contain a single enormous "message"; loading it in full on every refresh froze the app.
         */
        const val SHOWN_CHARS = 600
        private const val COLUMNS =
            "id, sent_at, from_me, substr(body, 1, $SHOWN_CHARS) AS body, length(body) AS body_length, media, source, status, uid, kind, reply_to, received_at"

        /** Upgrades older databases step by step, each step in one transaction, keeping every message. */
        private fun migrate(db: SQLiteDatabase) {
            val version = db.rawQuery("PRAGMA user_version", arrayOf<String>()).use { if (it.moveToFirst()) it.getInt(0) else 0 }
            check(version <= SCHEMA_VERSION) { "database is newer than this app" }
            if (version < 2) {
                db.beginTransaction()
                try {
                    // Live messages: their own id (for receipts and dedup) and delivery status.
                    db.execSQL("ALTER TABLE messages ADD COLUMN uid TEXT")
                    db.execSQL("ALTER TABLE messages ADD COLUMN status TEXT")
                    db.execSQL("CREATE UNIQUE INDEX messages_by_uid ON messages(uid) WHERE uid IS NOT NULL")
                    // This phone's identity: Signal identity, device-auth key for Tor requests, onion service key.
                    db.execSQL(
                        "CREATE TABLE account(singleton INTEGER PRIMARY KEY CHECK(singleton = 1), identity_key_pair BLOB NOT NULL, " +
                            "registration_id INTEGER NOT NULL, device_id TEXT NOT NULL, auth_seed BLOB NOT NULL, onion_key TEXT, onion TEXT)",
                    )
                    // The one partner: everything pinned from their signed invite.
                    db.execSQL(
                        "CREATE TABLE partner(singleton INTEGER PRIMARY KEY CHECK(singleton = 1), device_id TEXT NOT NULL, " +
                            "registration_id INTEGER NOT NULL, onion TEXT NOT NULL, auth_key BLOB NOT NULL, identity_key BLOB NOT NULL, " +
                            "verified INTEGER NOT NULL DEFAULT 0, identity_changed INTEGER NOT NULL DEFAULT 0, paired_at INTEGER NOT NULL)",
                    )
                    db.execSQL("CREATE TABLE signal_prekeys(id INTEGER PRIMARY KEY, record BLOB NOT NULL)")
                    db.execSQL("CREATE TABLE signal_signed_prekeys(id INTEGER PRIMARY KEY, record BLOB NOT NULL)")
                    db.execSQL("CREATE TABLE signal_kyber_prekeys(id INTEGER PRIMARY KEY, record BLOB NOT NULL)")
                    db.execSQL("CREATE TABLE signal_kyber_used(prekey_id INTEGER NOT NULL, signed_prekey_id INTEGER NOT NULL, base_key BLOB NOT NULL, PRIMARY KEY(prekey_id, signed_prekey_id, base_key))")
                    db.execSQL("CREATE TABLE signal_sessions(address TEXT PRIMARY KEY, record BLOB NOT NULL)")
                    db.execSQL("CREATE TABLE signal_identities(address TEXT PRIMARY KEY, identity_key BLOB NOT NULL)")
                    db.execSQL("CREATE TABLE signal_sender_keys(sender TEXT NOT NULL, distribution_id TEXT NOT NULL, record BLOB NOT NULL, PRIMARY KEY(sender, distribution_id))")
                    // Ciphertext waiting to be delivered, kept byte-for-byte so retries resend exactly the same thing.
                    db.execSQL("CREATE TABLE outbox(envelope_id TEXT PRIMARY KEY, message_uid TEXT, ciphertext BLOB NOT NULL, created_at INTEGER NOT NULL)")
                    // Envelopes already processed, so a resent one is acknowledged but never shown twice.
                    db.execSQL("CREATE TABLE seen_envelopes(envelope_id TEXT PRIMARY KEY, seen_at INTEGER NOT NULL)")
                    db.execSQL("PRAGMA user_version = 2")
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            if (version < 3) {
                db.beginTransaction()
                try {
                    // The partner's live location while they share it; deleted when they stop or it runs out.
                    db.execSQL(
                        "CREATE TABLE places(who TEXT PRIMARY KEY, lat REAL NOT NULL, lon REAL NOT NULL, accuracy REAL NOT NULL, " +
                            "battery INTEGER NOT NULL, at INTEGER NOT NULL, until INTEGER NOT NULL)",
                    )
                    // Map tiles fetched over Tor, kept encrypted here: which areas were looked at is private too.
                    db.execSQL("CREATE TABLE tiles(key TEXT PRIMARY KEY, png BLOB NOT NULL, used_at INTEGER NOT NULL)")
                    db.execSQL("PRAGMA user_version = 3")
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            if (version < 4) {
                db.beginTransaction()
                try {
                    // Everything either of you did for the shared pet; its state is replayed from these.
                    db.execSQL(
                        "CREATE TABLE pet_events(id TEXT PRIMARY KEY, at INTEGER NOT NULL, by_me INTEGER NOT NULL, " +
                            "care TEXT NOT NULL, species TEXT, name TEXT)",
                    )
                    db.execSQL("PRAGMA user_version = 4")
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            if (version < 5) {
                db.beginTransaction()
                try {
                    // "Us": daily answers, moods and dates, each shared with the partner.
                    db.execSQL("CREATE TABLE shared(id TEXT PRIMARY KEY, at INTEGER NOT NULL, by_me INTEGER NOT NULL, kind TEXT NOT NULL, data TEXT NOT NULL)")
                    db.execSQL("CREATE INDEX shared_by_kind ON shared(kind, at)")
                    db.execSQL("PRAGMA user_version = 5")
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            if (version < 6) {
                db.beginTransaction()
                try {
                    // Voice messages and photos: the message row says which, the bytes live here, encrypted like the rest.
                    db.execSQL("ALTER TABLE messages ADD COLUMN kind TEXT")
                    db.execSQL(
                        "CREATE TABLE attachments(uid TEXT PRIMARY KEY, kind TEXT NOT NULL, duration_ms INTEGER NOT NULL DEFAULT 0, " +
                            "width INTEGER NOT NULL DEFAULT 0, height INTEGER NOT NULL DEFAULT 0, wave TEXT NOT NULL DEFAULT '', data BLOB NOT NULL)",
                    )
                    db.execSQL("PRAGMA user_version = 6")
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            if (version < 7) {
                db.beginTransaction()
                try {
                    // Replies: which message each one answers.
                    db.execSQL("ALTER TABLE messages ADD COLUMN reply_to TEXT")
                    db.execSQL("PRAGMA user_version = 7")
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            if (version < 8) {
                db.beginTransaction()
                try {
                    // What Mochi can look up (mind/Memories): words, and a vector to find them by. memory_of says which messages
                    // each came from; when one of them goes, so does everything made from it.
                    db.execSQL("CREATE TABLE memories(id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT NOT NULL, at INTEGER NOT NULL, from_me INTEGER NOT NULL, text TEXT NOT NULL, vector BLOB, source TEXT)")
                    db.execSQL("CREATE TABLE memory_of(message INTEGER PRIMARY KEY, memory INTEGER)")
                    db.execSQL("CREATE INDEX memory_of_memory ON memory_of(memory)")
                    db.execSQL(
                        "CREATE TRIGGER forget_message AFTER DELETE ON messages BEGIN " +
                            "DELETE FROM memories WHERE id = (SELECT memory FROM memory_of WHERE message = OLD.id); " +
                            "DELETE FROM memory_of WHERE message = OLD.id OR memory = (SELECT memory FROM memory_of WHERE message = OLD.id); END",
                    )
                    db.execSQL("ALTER TABLE outbox ADD COLUMN later INTEGER NOT NULL DEFAULT 0")
                    // Calls you both agreed to record (Recordings): each side's sound in parts, and its words.
                    db.execSQL("CREATE TABLE calls(id TEXT PRIMARY KEY, at INTEGER NOT NULL, ms INTEGER NOT NULL DEFAULT 0, my_words TEXT, their_words TEXT, their_parts INTEGER NOT NULL DEFAULT 0, kept INTEGER NOT NULL DEFAULT 0, gone INTEGER NOT NULL DEFAULT 0)")
                    db.execSQL("CREATE TABLE call_parts(call TEXT NOT NULL, mine INTEGER NOT NULL, part INTEGER NOT NULL, data BLOB NOT NULL, PRIMARY KEY(call, mine, part))")
                    // Your own talk with Mochi. It stays on this phone.
                    db.execSQL("CREATE TABLE mochi_talk(id INTEGER PRIMARY KEY AUTOINCREMENT, at INTEGER NOT NULL, mine INTEGER NOT NULL, text TEXT NOT NULL, kind TEXT, picture BLOB, seen TEXT)")
                    db.execSQL("PRAGMA user_version = 8")
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            if (version < 9) {
                db.beginTransaction()
                try {
                    // Something said aloud to Mochi, until it is written down. Then the sound goes and the words stay.
                    db.execSQL("ALTER TABLE mochi_talk ADD COLUMN sound BLOB")
                    db.execSQL("PRAGMA user_version = 9")
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            if (version < 10) {
                db.beginTransaction()
                try {
                    // When it reached this phone, to say so if it came late (Arrival).
                    db.execSQL("ALTER TABLE messages ADD COLUMN received_at INTEGER")
                    db.execSQL("PRAGMA user_version = 10")
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
        }

        /** SQLCipher's raw-key form `x'<64 hex digits>'`, which skips its passphrase stretching: the key is already random. */
        internal fun sqlCipherRawKey(key: ByteArray): ByteArray {
            val hex = "0123456789abcdef"
            val raw = ByteArray(key.size * 2 + 3)
            raw[0] = 'x'.code.toByte()
            raw[1] = '\''.code.toByte()
            raw[raw.size - 1] = '\''.code.toByte()
            for (i in key.indices) {
                raw[2 + i * 2] = hex[(key[i].toInt() and 0xFF) ushr 4].code.toByte()
                raw[3 + i * 2] = hex[key[i].toInt() and 0x0F].code.toByte()
            }
            return raw
        }

        fun fingerprint(source: String, sentAt: Long, fromMe: Boolean, text: String, media: Boolean): String =
            Crypto.sha256("$source|$sentAt|$fromMe|$media|$text".encodeToByteArray()).joinToString("") { "%02x".format(it) }
    }
}
