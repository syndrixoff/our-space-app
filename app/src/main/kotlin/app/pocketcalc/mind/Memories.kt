package app.pocketcalc.mind

import android.content.ContentValues
import app.pocketcalc.pet.Remembered
import kotlin.math.roundToInt
import net.zetetic.database.sqlcipher.SQLiteDatabase

/** A message Mochi hasn't been through yet. */
class Unread(val id: Long, val at: Long, val fromMe: Boolean, val text: String, val kind: String?, val uid: String?)

/**
 * One thing said between you and Mochi. [seen] is what she made of a picture, a video or its sound, for her prompt.
 * [unwritten]: said aloud, and not written down yet.
 */
class TalkRow(val id: Long, val at: Long, val mine: Boolean, val text: String, val kind: String?, val picture: ByteArray?, val seen: String?, val unwritten: Boolean = false)

/**
 * What Mochi can look up, and your talk with her: in the vault's encrypted database and nowhere else. A memory made from a
 * message goes when the message goes (a trigger in the database, so nothing can forget to). Disappearing messages are never
 * stored, so they never get here.
 */
class Memories(private val db: SQLiteDatabase) {
    /** Messages she hasn't been through, newest first. [kinds]: which of "voice" and "photo" she can take in now, besides text. */
    fun unread(limit: Int, kinds: Set<String>, except: Set<Long> = emptySet()): List<Unread> = db.rawQuery(
        "SELECT id, sent_at, from_me, substr(body, 1, 1000), kind, uid FROM messages WHERE media = 0 AND id NOT IN (SELECT message FROM memory_of) " +
            "AND (kind IS NULL${kinds.joinToString("") { " OR kind = '$it'" }})${if (except.isEmpty()) "" else " AND id NOT IN (${except.joinToString()})"} " +
            "ORDER BY sent_at DESC, id DESC LIMIT $limit",
        arrayOf<String>(),
    ).use { c -> buildList { while (c.moveToNext()) add(Unread(c.getLong(0), c.getLong(1), c.getInt(2) == 1, c.getString(3), c.getString(4), c.getString(5))) } }

    /** She has been through [message]; [text] is null if there was nothing worth keeping in it. */
    fun keep(message: Unread, text: String?, vector: ByteArray?) = inTransaction {
        // Deleted while she was busy with it: then nothing of it may stay.
        val there = db.rawQuery("SELECT 1 FROM messages WHERE id = ?", arrayOf(message.id.toString())).use { it.moveToFirst() }
        if (there) {
            val memory = if (text == null) null else add(message.kind ?: "text", message.at, message.fromMe, text, vector, null)
            db.insertWithOnConflict("memory_of", null, ContentValues().apply {
                put("message", message.id)
                put("memory", memory)
            }, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    /** Something that isn't a message: said in a recorded call ([source] is its id), or shown to her. */
    fun keep(kind: String, at: Long, fromMe: Boolean, text: String, vector: ByteArray?, source: String?) = inTransaction { add(kind, at, fromMe, text, vector, source) }

    private fun add(kind: String, at: Long, fromMe: Boolean, text: String, vector: ByteArray?, source: String?): Long =
        db.insertOrThrow("memories", null, ContentValues().apply {
            put("kind", kind)
            put("at", at)
            put("from_me", if (fromMe) 1 else 0)
            put("text", text)
            put("vector", vector)
            put("source", source)
        })

    /** What was heard or seen in these messages, by message id. */
    fun taken(ids: Collection<Long>): Map<Long, String> = if (ids.isEmpty()) emptyMap() else db.rawQuery(
        "SELECT o.message, m.text FROM memory_of o JOIN memories m ON m.id = o.memory WHERE o.message IN (${ids.joinToString()})", arrayOf<String>(),
    ).use { c -> buildMap { while (c.moveToNext()) put(c.getLong(0), c.getString(1)) } }

    /**
     * The memories nearest to [vector] in meaning, or sharing [asked]'s words, best first, with what was written right after
     * the best ones: the answer is often in the next message. Without a vector, by words alone. Small talk finds nothing.
     * [asked] is empty for something said aloud: then the vector, made from its sound, is all there is.
     */
    fun find(asked: String, vector: ByteArray?, you: String, partner: String, limit: Int = 6): List<Remembered> {
        val words = words(asked)
        if (words.isEmpty() && (vector == null || asked.isNotBlank())) return emptyList()
        val score = HashMap<Long, Float>()
        if (vector != null) nearest(vector) { id, near -> if (near >= NEAR) score[id] = near }
        // The database looks for the words: reading a long history out of it to compare here takes seconds.
        if (words.isNotEmpty()) db.rawQuery("SELECT id, text FROM memories WHERE ${words.joinToString(" OR ") { "text LIKE ?" }} ORDER BY id DESC LIMIT $MOST_BY_WORDS", words.map { "%$it%" }.toTypedArray()).use { c ->
            while (c.moveToNext()) {
                val shared = words(c.getString(1)).let { theirs -> words.count { it in theirs } } / words.size.toFloat()
                val near = score[c.getLong(0)]
                if (near != null || shared >= SHARED) score[c.getLong(0)] = (near ?: if (vector == null) 0f else NEAR) + WORDS_WEIGH * shared
            }
        }
        class Hit(val score: Float, val id: Long)
        val hits = score.map { Hit(it.value, it.key) }
        val best = hits.maxOfOrNull { it.score } ?: return emptyList()
        val ids = LinkedHashSet<Long>()
        hits.filter { it.score >= best - SPREAD }.sortedByDescending { it.score }.take(limit).forEachIndexed { i, hit ->
            ids += hit.id
            if (i < FOLLOWED) ids += after(hit.id)
        }
        return ids.take(limit + FOLLOWED).mapNotNull { id ->
            db.rawQuery("SELECT kind, at, from_me, text FROM memories WHERE id = ?", arrayOf(id.toString())).use { c ->
                if (c.moveToFirst()) Remembered(c.getLong(1), told(c.getString(0), if (c.getInt(2) == 1) you else partner, c.getString(3))) else null
            }
        }
    }

    /** Every vector, kept in memory while unlocked, as reading them all from the database is slow. Ids are never used twice. */
    private var ids = LongArray(0)
    private var vectors = arrayOfNulls<ByteArray>(0)
    private var loaded = 0

    @Synchronized
    private fun nearest(to: ByteArray, each: (Long, Float) -> Unit) {
        load()
        // Something was deleted since: start over, so what is gone is gone here too.
        if (loaded != count()) {
            reload()
            load()
        }
        for (i in 0 until loaded) vectors[i]?.takeIf { it.size == to.size }?.let { each(ids[i], likeness(to, it)) }
    }

    private fun load() {
        db.rawQuery("SELECT id, vector FROM memories WHERE id > ? ORDER BY id", arrayOf((if (loaded == 0) 0 else ids[loaded - 1]).toString())).use { c ->
            while (c.moveToNext()) {
                if (loaded == ids.size) {
                    ids = ids.copyOf(maxOf(256, loaded * 2))
                    vectors = vectors.copyOf(ids.size)
                }
                ids[loaded] = c.getLong(0)
                vectors[loaded++] = c.getBlob(1)
            }
        }
    }

    /** After anything was forgotten, so its meaning doesn't linger here either. */
    @Synchronized
    fun reload() {
        loaded = 0
        ids = LongArray(0)
        vectors = arrayOfNulls(0)
    }

    /** What was written or said next, soon after memory [id], in the chat or the same call. */
    private fun after(id: Long): List<Long> = db.rawQuery(
        "SELECT n.id FROM memories m JOIN memories n ON n.kind = m.kind AND n.source IS m.source AND n.at BETWEEN m.at AND m.at + $SOON_MS AND n.id != m.id " +
            "WHERE m.id = ? AND m.kind IN ('text', '$CALL') AND (n.at > m.at OR n.id > m.id) ORDER BY n.at, n.id LIMIT 2", arrayOf(id.toString()),
    ).use { c -> buildList { while (c.moveToNext()) add(c.getLong(0)) } }

    fun count(): Int = db.rawQuery("SELECT COUNT(*) FROM memories", arrayOf<String>()).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    /** Forgets everything she looked up; the messages themselves stay. */
    fun forget() = inTransaction {
        reload()
        db.execSQL("DELETE FROM memory_of")
        db.execSQL("DELETE FROM memories")
    }

    fun forgetSource(source: String) {
        reload()
        db.execSQL("DELETE FROM memories WHERE source = ?", arrayOf<Any>(source))
    }

    /** The talk with her, oldest first, the newest [limit] of it. */
    fun talk(limit: Int): List<TalkRow> = db.rawQuery("SELECT id, at, mine, text, kind, picture, seen, sound IS NOT NULL FROM mochi_talk ORDER BY id DESC LIMIT $limit", arrayOf<String>()).use { c ->
        buildList { while (c.moveToNext()) add(TalkRow(c.getLong(0), c.getLong(1), c.getInt(2) == 1, c.getString(3), c.getString(4), c.getBlob(5), c.getString(6), c.getInt(7) == 1)) }.asReversed()
    }

    fun said(at: Long, mine: Boolean, text: String, kind: String? = null, picture: ByteArray? = null, seen: String? = null, sound: ByteArray? = null) {
        db.insertOrThrow("mochi_talk", null, ContentValues().apply {
            put("at", at)
            put("mine", if (mine) 1 else 0)
            put("text", text)
            put("kind", kind)
            put("picture", picture)
            put("seen", seen)
            put("sound", sound)
        })
    }

    /** The oldest thing said aloud that isn't written down yet: its id, when, and the voice clip. */
    fun unwritten(except: Set<Long>): Triple<Long, Long, ByteArray>? = db.rawQuery(
        "SELECT id, at, sound FROM mochi_talk WHERE sound IS NOT NULL${if (except.isEmpty()) "" else " AND id NOT IN (${except.joinToString()})"} ORDER BY id LIMIT 1", arrayOf<String>(),
    ).use { if (it.moveToFirst()) Triple(it.getLong(0), it.getLong(1), it.getBlob(2)) else null }

    /** What she answered to talk row [id]. */
    fun replyTo(id: Long): String? = db.rawQuery("SELECT text FROM mochi_talk WHERE id > ? AND mine = 0 ORDER BY id LIMIT 1", arrayOf(id.toString())).use { if (it.moveToFirst()) it.getString(0) else null }

    /**
     * What was said aloud, now in [words]: the sound goes. [remember]: she can look it up later, by [vector] too.
     * False if the talk was cleared meanwhile, and then nothing of it is kept.
     */
    fun written(id: Long, at: Long, words: String, remember: Boolean, vector: ByteArray?): Boolean {
        var there = false
        inTransaction {
            there = db.update("mochi_talk", ContentValues().apply { put("text", words); putNull("sound") }, "id = ?", arrayOf(id.toString())) > 0
            if (there && remember) add(TOLD, at, true, words, vector, null)
        }
        return there
    }

    /** Clears the talk, and what she kept of the things shown to her in it. */
    fun clearTalk() = inTransaction {
        reload()
        db.execSQL("DELETE FROM mochi_talk")
        db.execSQL("DELETE FROM memories WHERE kind IN ('$SHOWN', '$TOLD')")
    }

    private inline fun inTransaction(work: () -> Unit) {
        db.beginTransaction()
        try {
            work()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    companion object {
        const val SHOWN = "shown"
        const val TOLD = "told"
        const val CALL = "call"
        /** Below these a memory isn't about what was asked. */
        private const val NEAR = 0.72f
        /** Nor when others are this much nearer. */
        private const val SPREAD = 0.12f
        /** This many of the best bring along what came right after. */
        private const val FOLLOWED = 3
        private const val SOON_MS = 30 * 60_000L
        private const val SHARED = 0.5f
        private const val WORDS_WEIGH = 0.2f
        private const val MOST_BY_WORDS = 1_000

        /** A memory as she reads it. What she saw is always marked as her guess. */
        fun told(kind: String, who: String, text: String): String = when (kind) {
            "voice" -> "$who, in a voice message: $text"
            "photo" -> "$who sent a photo. It seems to show: $text"
            CALL -> "$who, in a call: $text"
            TOLD -> "$who told you: $text"
            SHOWN -> "$who showed you something. $text"
            else -> "$who: $text"
        }

        /** Words worth matching: long enough to mean something. */
        fun words(text: String): Set<String> = Regex("[\\p{L}\\p{N}']{4,}").findAll(text.lowercase().replace('\u2019', '\'')).map { it.value }.filterNot { it in common }.toSet()

        /** A unit vector in a quarter of the space. */
        fun pack(vector: FloatArray): ByteArray = ByteArray(vector.size) { (vector[it] * 127f).roundToInt().coerceIn(-127, 127).toByte() }

        fun likeness(a: ByteArray, b: ByteArray): Float {
            var dot = 0
            var aa = 0
            var bb = 0
            for (i in a.indices) {
                dot += a[i] * b[i]
                aa += a[i] * a[i]
                bb += b[i] * b[i]
            }
            return if (aa == 0 || bb == 0) 0f else (dot / Math.sqrt(aa.toDouble() * bb)).toFloat()
        }

        private val common = setOf("about", "again", "been", "both", "could", "does", "doing", "don't", "from", "have", "just", "know", "like", "really", "said", "should",
            "something", "that", "that's", "their", "them", "then", "there", "they", "thing", "think", "this", "want", "were", "what", "what's", "when", "where", "which", "will", "with", "would", "your", "you're")
    }
}
