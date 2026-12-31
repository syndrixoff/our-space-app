package app.pocketcalc.data

import android.content.ContentValues
import app.pocketcalc.chat.WirePayload
import app.pocketcalc.mind.Heard
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.UUID
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject

/** A recorded call: when, how long, and what each of you said (null until it's written down). [theirsHere]: their voice arrived whole. */
class RecordedCall(val id: String, val at: Long, val ms: Long, val mine: List<Heard>?, val theirs: List<Heard>?, val theirsHere: Boolean)

/**
 * Calls you both agreed to record, in the vault's database only. Each phone records its own microphone and sends that track
 * and its words to the other, end-to-end encrypted. Deleting one deletes it on both phones, with Mochi's memory of it.
 */
class Recordings(private val db: SQLiteDatabase, private val send: (WirePayload) -> Unit) {
    /** You both just agreed. Only a recording begun here is ever accepted from the partner. */
    fun begin(id: String, at: Long) {
        db.insertWithOnConflict("calls", null, ContentValues().apply {
            put("id", id)
            put("at", at)
        }, SQLiteDatabase.CONFLICT_IGNORE)
    }

    /** The recording is over: keeps this phone's [track] and sends it. */
    fun end(id: String, track: ByteArray, ms: Long) = inTransaction {
        db.execSQL("UPDATE calls SET ms = MAX(ms, ?) WHERE id = ?", arrayOf<Any>(ms, id))
        if (track.isEmpty()) return@inTransaction
        val parts = (track.size + PART - 1) / PART
        for (part in 0 until parts) {
            val data = track.copyOfRange(part * PART, minOf(track.size, (part + 1) * PART))
            put(id, true, part, data)
            send(WirePayload.CallTrack(fresh(), id, part, parts, ms, Base64.getEncoder().encodeToString(data)))
        }
    }

    /** Must run inside the messenger's transaction. */
    fun received(track: WirePayload.CallTrack) {
        if (!known(track.of)) return
        put(track.of, false, track.part, Base64.getDecoder().decode(track.data))
        db.execSQL("UPDATE calls SET their_parts = ?, ms = MAX(ms, ?) WHERE id = ?", arrayOf<Any>(track.parts, track.ms, track.of))
    }

    fun received(words: WirePayload.CallWords) {
        if (known(words.of)) db.execSQL("UPDATE calls SET their_words = ? WHERE id = ?", arrayOf<Any>(write(read(words.words)), words.of))
    }

    /** The oldest recording whose words this phone hasn't written down yet: its id. */
    fun unheard(): String? = db.rawQuery(
        "SELECT id FROM calls WHERE gone = 0 AND my_words IS NULL AND id IN (SELECT call FROM call_parts WHERE mine = 1) ORDER BY at LIMIT 1", arrayOf<String>(),
    ).use { if (it.moveToFirst()) it.getString(0) else null }

    /** What this phone's owner said, written down: kept, and sent to the partner. */
    fun heard(id: String, words: List<Heard>) = inTransaction {
        if (!known(id)) return@inTransaction
        val text = write(words)
        db.execSQL("UPDATE calls SET my_words = ? WHERE id = ?", arrayOf<Any>(text, id))
        send(WirePayload.CallWords(fresh(), id, text))
    }

    /** Newest first. */
    fun all(): List<RecordedCall> = db.rawQuery(
        "SELECT id, at, ms, my_words, their_words, their_parts, (SELECT COUNT(*) FROM call_parts WHERE call = id AND mine = 0) FROM calls WHERE gone = 0 AND ms > 0 ORDER BY at DESC",
        arrayOf<String>(),
    ).use { c ->
        buildList { while (c.moveToNext()) add(RecordedCall(c.getString(0), c.getLong(1), c.getLong(2), c.getString(3)?.let(::read), c.getString(4)?.let(::read), c.getInt(5) in 1..c.getInt(6))) }
    }

    /** One side's packets, as far as they arrived without a gap. */
    fun track(id: String, mine: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        db.rawQuery("SELECT part, data FROM call_parts WHERE call = ? AND mine = ? ORDER BY part", arrayOf(id, if (mine) "1" else "0")).use { c ->
            var next = 0
            while (c.moveToNext() && c.getInt(0) == next++) out.write(c.getBlob(1))
        }
        return out.toByteArray()
    }

    /** The side of a recording whose words Mochi hasn't taken in: its call, and whether it's yours. */
    fun unread(): Pair<RecordedCall, Boolean>? = db.rawQuery(
        "SELECT id, CASE WHEN my_words IS NOT NULL AND kept & 1 = 0 THEN 1 ELSE 0 END FROM calls WHERE gone = 0 AND ms > 0 AND " +
            "((my_words IS NOT NULL AND kept & 1 = 0) OR (their_words IS NOT NULL AND kept & 2 = 0)) LIMIT 1", arrayOf<String>(),
    ).use { c -> if (c.moveToFirst()) c.getString(0) to (c.getInt(1) == 1) else null }?.let { (id, mine) -> all().firstOrNull { it.id == id }?.to(mine) }

    fun markRead(id: String, mine: Boolean) = db.execSQL("UPDATE calls SET kept = kept | ? WHERE id = ?", arrayOf<Any>(if (mine) 1 else 2, id))

    /** She forgot everything: she may read them again later. */
    fun forgotten() = db.execSQL("UPDATE calls SET kept = 0")

    /** Deletes it here, and on the partner's phone as soon as that is reached. */
    fun delete(id: String) = inTransaction {
        if (!known(id)) return@inTransaction
        forget(id)
        send(WirePayload.CallForget(fresh(), id))
    }

    /** Removes everything of it. The bare id stays, so a part that arrives late isn't kept. */
    fun forget(id: String) {
        db.delete("call_parts", "call = ?", arrayOf(id))
        db.delete("memories", "source = ?", arrayOf(id))
        db.execSQL("UPDATE calls SET gone = 1, ms = 0, my_words = NULL, their_words = NULL WHERE id = ?", arrayOf<Any>(id))
    }

    private fun known(id: String) = db.rawQuery("SELECT 1 FROM calls WHERE id = ? AND gone = 0", arrayOf(id)).use { it.moveToFirst() }

    private fun put(id: String, mine: Boolean, part: Int, data: ByteArray) {
        db.insertWithOnConflict("call_parts", null, ContentValues().apply {
            put("call", id)
            put("mine", if (mine) 1 else 0)
            put("part", part)
            put("data", data)
        }, SQLiteDatabase.CONFLICT_IGNORE)
    }

    private fun inTransaction(work: () -> Unit) {
        db.beginTransaction()
        try {
            work()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun fresh() = UUID.randomUUID().toString()

    companion object {
        /** Fits one encrypted envelope, as photos and voice messages do. */
        private const val PART = 280_000

        fun write(words: List<Heard>): String = JSONArray().apply { words.forEach { put(JSONObject().put("from", it.fromMs).put("to", it.toMs).put("text", it.text)) } }.toString()

        fun read(json: String): List<Heard> = JSONArray(json).let { all ->
            List(all.length()) { all.getJSONObject(it).let { one -> Heard(one.getLong("from").coerceAtLeast(0), one.getLong("to").coerceAtLeast(0), one.getString("text")) } }
        }
    }
}
