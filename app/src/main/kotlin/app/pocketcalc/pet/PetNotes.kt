package app.pocketcalc.pet

import app.pocketcalc.together.SharedItem
import org.json.JSONObject

/** What can be hidden with the pet for the other one to find. */
enum class Hidden(val id: String, val emoji: String, val title: String) {
    NOTE("note", "💌", "a note"),
    KISS("kiss", "💋", "a kiss"),
    HUG("hug", "🤗", "a hug"),
    FLOWER("flower", "🌸", "a flower");

    companion object {
        fun of(id: String?): Hidden? = entries.firstOrNull { it.id == id }
    }
}

/** One hidden thing. [text] is only for a note. */
data class HiddenNote(val id: String, val at: Long, val byMe: Boolean, val kind: Hidden, val text: String?)

/** Something your partner hid that you found, kept to look back on. */
data class Keepsake(val note: HiddenNote, val foundAt: Long)

/**
 * Hidden notes: either of you hides a short note (or a kiss, a hug, a flower) with the pet for the other to find.
 *
 * They travel as end-to-end encrypted shared items, [NOTE] and then [FOUND] once the other has opened it, and live only
 * in the vault's database. An older app stores them like any shared item it doesn't know and never shows them. A
 * note's text never reaches the pet's model, her memory, a log or a notification. No Android here.
 */
object PetNotes {
    const val NOTE = "pet_note"
    const val FOUND = "pet_note_found"
    const val MAX_CHARS = 200

    /** A note as it may be hidden: trimmed, no control characters but line breaks, at most [MAX_CHARS] characters (an emoji is one). Null if blank. */
    fun clean(text: String): String? {
        val kept = text.replace("\r\n", "\n").filter { it == '\n' || !it.isISOControl() }.trim()
        if (kept.isEmpty()) return null
        return if (kept.codePointCount(0, kept.length) <= MAX_CHARS) kept else kept.substring(0, kept.offsetByCodePoints(0, MAX_CHARS)).trimEnd()
    }

    /** What's shared when you hide something. A note needs its text; the others carry none. */
    fun data(kind: Hidden, text: String? = null): JSONObject {
        val o = JSONObject().put("kind", kind.id)
        if (kind == Hidden.NOTE) o.put("text", requireNotNull(text?.let(::clean)) { "a note needs words" })
        return o
    }

    /** What's shared once you've opened something hidden for you: only now does your partner see it was found. */
    fun found(noteId: String): JSONObject = JSONObject().put("note", noteId)

    /** A shared item as a hidden note, or null if it isn't one this version understands. */
    fun parse(item: SharedItem): HiddenNote? {
        if (item.kind != NOTE) return null
        val kind = Hidden.of(item.data.optString("kind", "")) ?: return null
        val text = if (kind == Hidden.NOTE) clean(item.data.optString("text", "")) ?: return null else null
        return HiddenNote(item.id, item.at, item.byMe, kind, text)
    }

    /**
     * Where things stand. [forMe] is the next thing your partner hid that you haven't found (oldest first: one at a
     * time). [mine] is what you hid that they haven't opened yet; while it waits you can't hide another.
     * [mineFoundAt] says when they opened your latest one, if they have.
     */
    data class State(val forMe: HiddenNote?, val mine: HiddenNote?, val mineFoundAt: Long?, val keepsakes: List<Keepsake>) {
        val canHide: Boolean get() = mine == null

        companion object {
            val NONE = State(null, null, null, emptyList())
        }
    }

    /** [notes] are the shared items of kind [NOTE], [founds] of kind [FOUND]. */
    fun state(notes: List<SharedItem>, founds: List<SharedItem>): State {
        val parsed = notes.mapNotNull(::parse)
        val iFound = foundTimes(founds, byMe = true)
        val theyFound = foundTimes(founds, byMe = false)
        val latestMine = parsed.filter { it.byMe }.maxByOrNull { it.at }
        return State(
            forMe = parsed.filter { !it.byMe && it.id !in iFound }.minByOrNull { it.at },
            mine = latestMine?.takeIf { it.id !in theyFound },
            mineFoundAt = latestMine?.let { theyFound[it.id] },
            keepsakes = parsed.filter { !it.byMe && it.id in iFound }.map { Keepsake(it, iFound.getValue(it.id)) }.sortedByDescending { it.foundAt },
        )
    }

    /** The rows to delete to forget your keepsakes: what you found, and your "found" marks for it, so nothing reappears. */
    fun keepsakeRows(notes: List<SharedItem>, founds: List<SharedItem>): Map<String, List<String>> {
        val kept = state(notes, founds).keepsakes.map { it.note.id }.toSet()
        return mapOf(
            NOTE to kept.toList(),
            FOUND to founds.filter { it.byMe && it.data.optString("note") in kept }.map { it.id },
        )
    }

    private fun foundTimes(founds: List<SharedItem>, byMe: Boolean): Map<String, Long> =
        founds.filter { it.byMe == byMe }.mapNotNull { f -> f.data.optString("note", "").takeIf { it.isNotEmpty() }?.let { it to f.at } }
            .groupBy({ it.first }, { it.second }).mapValues { (_, times) -> times.min() }
}
