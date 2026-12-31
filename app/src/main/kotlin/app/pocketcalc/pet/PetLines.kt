package app.pocketcalc.pet

import org.json.JSONObject
import kotlin.random.Random

/** What the pet calls the two of you. Both optional: without them it says "you" and "your partner". */
data class Names(val you: String?, val partner: String?)

/** Why a reply from the model wasn't shown. */
enum class Rejection {
    /** The model gave nothing back (it failed). */
    NO_REPLY,
    /** The model took longer than PetSpeaker.REPLY_TIMEOUT_MS. */
    TIMEOUT,
    /** Not the JSON it should be: PetBrain.parse() said no. */
    PARSE,
    /** Claims a fact the input doesn't hold: PetRules.isGrounded() said no. */
    GROUNDED,
    /** Sleepy or hungry when she isn't: PetRules.fitsState() said no. */
    STATE,
    /** Too close to one of the last 10 lines, or to a disliked one: PetBrain.isRepeat(). */
    REPEAT,
    /** Non-ASCII outside the pet's name, the nicknames and taught words. */
    NOT_ASCII,
    /** Says she "knows you're okay", which the app can't know, or calls it a fight or blames someone (PetRules.takesSides). */
    BANNED,
}

/**
 * The pet's words around the model: the input it's given, the checks its replies must pass, and the built-in
 * lines used instead (SOS always; otherwise when the model is missing, slow, or fails twice). No Android here.
 */
object PetLines {
    /** Never shown, from the model or the built-in lines. */
    const val BANNED = "knows you're okay"

    // Match imperatives at a clause boundary. "I read it" and "No need to reply" are different.
    private val messageCommand = Regex(
        """(?:^|[.!?,:;])\s*(?:please\s+)?(?:go\s+)?(?:read\s+(?:it|that|this|(?:the|your|their)\s+(?:message|text))|reply|text\s+back|write\s+back)\b""",
        RegexOption.IGNORE_CASE,
    )

    private fun barred(line: String) = BANNED in line.lowercase() || messageCommand.containsMatchIn(line)

    private val APP_TO_MODEL = mapOf("hug" to "hugged", "feed" to "fed", "play" to "played", "pet" to "petted", "poke" to "poked")

    /** The app's name for something done to the pet ("feed", "poke") → the model's event. Other events already match. */
    fun event(app: String): String = APP_TO_MODEL[app] ?: app.also { require(it in PetBrain.EVENTS) { "unknown pet event: $it" } }

    /** The model's event for shared care, or null for care that isn't an event (adopting, renaming). */
    fun event(care: Care): String? = APP_TO_MODEL[care.id]

    /** The Full bar shows how fed she is; the model wants how hungry. Happiness, energy and bond run the same way (100 = good). */
    fun hunger(full: Int): Int = 100 - full

    /** What the Full bar shows. */
    fun full(state: PetState): Int = 100 - state.hunger

    /** Too tired for lively lines: the same test PetRules.allowed() uses for sleepy moods. */
    fun tired(time: String, energy: Int): Boolean = time == "late_night" || energy < 20

    /** The model's input for one event. Key order matters, so PetBrain.input() builds it. */
    fun input(state: PetState, names: Names, time: String, online: String, type: String, by: String, recent: List<String>, memory: String?, chat: String? = null): String =
        PetBrain.input(
            petName = state.name, species = state.species.id, stage = state.stage.id,
            hunger = hunger(full(state)), happiness = state.happiness, energy = state.energy, bond = state.bond,
            time = time, streak = state.streak, online = online, you = names.you, partner = names.partner,
            eventType = type, eventBy = by, recent = recent, memory = memory, chat = chat,
        )

    /** Everything a reply is checked against: what was sent to the model, and what was said lately. */
    class Check(
        val type: String,
        val streak: Int,
        val time: String,
        val hunger: Int,
        val energy: Int,
        /** The memory block that was sent with this event, or null. */
        val memory: String?,
        val lastLines: List<String>,
        val disliked: Collection<String>,
        /** The pet's name, both nicknames and taught words: the only places non-ASCII is fine. */
        val ownWords: List<String>,
    )

    /** Why [raw] can't be shown, or null if it can. Checks run in this order: parse, isGrounded, fitsState, isRepeat, text. */
    fun rejection(raw: String, c: Check): Rejection? {
        val reply = PetBrain.parse(raw) ?: return Rejection.PARSE
        return wordsRejection(reply.say, c, repeats = true)
    }

    /**
     * Why these words can't be shown, or null if they can: everything [rejection] checks except the JSON. Also run on
     * the first sentences of a reply that's still being written ([repeats] false: a part can't be judged as a repeat).
     */
    fun wordsRejection(say: String, c: Check, repeats: Boolean): Rejection? {
        val m = c.memory?.let { runCatching { JSONObject(it) }.getOrNull() }
        val grounded = PetRules.isGrounded(
            say, c.type, c.streak,
            days = m?.takeIf { it.has("days") }?.getInt("days"),
            now = m?.takeIf { it.has("now") }?.getString("now"),
            yesterday = m?.takeIf { it.has("yesterday") }?.getString("yesterday"),
            likes = m?.optJSONArray("likes")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty(),
        )
        return when {
            !grounded -> Rejection.GROUNDED
            !PetRules.fitsState(say, c.type, c.time, c.hunger, c.energy) -> Rejection.STATE
            repeats && PetBrain.isRepeat(say, c.lastLines.takeLast(10) + c.disliked) -> Rejection.REPEAT
            !plain(say, c.ownWords) -> Rejection.NOT_ASCII
            barred(say) || PetRules.takesSides(say) -> Rejection.BANNED
            else -> null
        }
    }

    /** The shortest opening that counts as starting a recent line again: a name or "Hi!" alone doesn't. */
    private const val SAME_OPENING = 12

    /**
     * True if [words], the first words shown of a line still being written, repeat one of the last lines or a disliked
     * one: as a whole, or as the way that line began.
     */
    fun repeatsLately(words: String, c: Check): Boolean {
        val lately = c.lastLines.takeLast(10) + c.disliked
        return PetBrain.isRepeat(words, lately) || words.length >= SAME_OPENING && lately.any { it.startsWith(words, ignoreCase = true) }
    }

    /** True if [say] is plain ASCII once the pet's own words are taken out. */
    fun plain(say: String, ownWords: List<String>): Boolean =
        ownWords.filter { it.isNotBlank() }.sortedByDescending { it.length }
            .fold(say) { s, w -> s.replace(w, "", ignoreCase = true) }
            .all { it.code < 128 }

    /**
     * A built-in line for this event and who did it ("fed/partner"), placeholders filled, or null if none fits.
     * Never a disliked line; a recent one only when nothing else is left.
     */
    fun fallback(
        lines: Map<String, List<String>>, type: String, by: String, names: Names, streak: Int, species: String,
        tired: Boolean, lastLines: List<String>, disliked: Collection<String>, random: Random = Random.Default,
    ): String? {
        val fitting = lines["$type/$by"].orEmpty()
            .filterNot { barred(it) }
            .filterNot { "{Y}" in it && names.you == null }
            .filterNot { tired && it.startsWith("*") }
            .map { fill(it.removePrefix("*"), names, streak, species) }
            .filterNot { disliked.isNotEmpty() && PetBrain.isRepeat(it, disliked.toList()) }
        return fitting.filterNot { PetBrain.isRepeat(it, lastLines.takeLast(10)) }.ifEmpty { fitting }.randomOrNull(random)
    }

    /** An SOS line, straight from sos_lines: worried, looking around, no emoji. */
    fun sos(prompt: PetPrompt, type: String, names: Names, random: Random = Random.Default): PetReply {
        require(type in PetBrain.SOS) { "not an SOS: $type" }
        return PetReply(fill(prompt.sos.getValue(type).random(random), names, 0, ""), prompt.sosMood, prompt.sosAnim, "")
    }

    /**
     * {P} and {p}: the partner's nickname, or "Your partner" / "your partner" ({P} is capitalised only where a
     * sentence starts). {Y}: your nickname. {S}: the streak. {A}: the species.
     */
    // Both braces escaped: Android's regex engine (ICU) rejects a bare "}" after an escaped "{".
    fun fill(line: String, names: Names, streak: Int, species: String): String =
        Regex("\\{P\\}").replace(line) { m -> names.partner ?: if (sentenceStart(line, m.range.first)) "Your partner" else "your partner" }
            .replace("{p}", names.partner ?: "your partner")
            .replace("{Y}", names.you.orEmpty())
            .replace("{S}", streak.toString())
            .replace("{A}", species)

    private fun sentenceStart(s: String, at: Int): Boolean = s.substring(0, at).trimEnd().let { it.isEmpty() || it.last() in ".!?" }
}
