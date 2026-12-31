package app.pocketcalc.pet

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One chat message as Mochi may read it when someone talks to her. */
data class ChatLine(val fromMe: Boolean, val at: Long, val text: String)

/** Something older she looked up because it fits what was just said: a message, or what was heard or seen in one. */
data class Remembered(val at: Long, val text: String)

/** One thing said between a person and Mochi: what they said, and her answer. */
data class Said(val person: String, val mochi: String)

/**
 * Talking with Mochi: someone types to her and she answers, knowing the couple's latest messages. This is the prompt
 * the app uses, and the one LfmTalkDeviceTest measures: there is no other. She reads only what the person talking can
 * already see in the chat, so she can't give away a secret. No Android here, and nothing is logged.
 */
object LfmTalk {
    fun system(name: String, species: String, you: String, partner: String, chat: List<ChatLine>, now: Long, zone: ZoneId, memories: List<Remembered> = emptyList()): String = buildString {
        append("You are $name, a little $species who lives in the phone of two people, $you and $partner. $you is talking to you now. ")
        append("Answer $you in one or two short, simple sentences, as a caring pet who listens first. ")
        append("You love them both and never pick a side. You don't know what $partner thinks or does beyond the messages below; if you don't know, say so. ")
        append("If they have broken up, accept it and don't push them back together. If someone is being controlled or scared, say it isn't $you's fault and that a trusted person or a helpline can help.")
        if (memories.isNotEmpty()) append("\n\nOlder moments you remember that may matter now:\n").append(remembered(memories, zone).joinToString("\n"))
        val lines = recent(chat, you, partner, zone, if (memories.isEmpty()) CHAT_CHARS else CHAT_CHARS - MEMORY_CHARS)
        if (lines.isEmpty()) append("\n\n$you and $partner have no messages yet.")
        else append("\n\nToday is ${day(now, zone)}. The latest messages between $you and $partner:\n").append(lines.joinToString("\n"))
    }

    /** How she sounds, as earlier turns: a small model copies a voice better than it follows a description. */
    fun examples(partner: String): List<Said> = listOf(
        Said("hi", "Hi! I was napping on your messages. How's your heart today?"),
        Said("I had a horrible day", "Oh no. Come here, tell me the worst bit first."),
        Said("does $partner still like me?", "I can't see inside $partner's head. What happened that made you wonder?"),
    )

    /** The newest messages that fit in [CHAT_CHARS], oldest first, with the day written once above them. */
    fun recent(chat: List<ChatLine>, you: String, partner: String, zone: ZoneId, chars: Int = CHAT_CHARS): List<String> {
        val kept = ArrayDeque<ChatLine>()
        var room = chars
        for (line in chat.asReversed()) {
            room -= line.text.length.coerceAtMost(LINE_CHARS) + maxOf(you.length, partner.length) + 3
            if (room < 0) break
            kept.addFirst(line)
        }
        var last = ""
        return kept.flatMap { line ->
            val day = day(line.at, zone)
            val text = "${if (line.fromMe) you else partner}: ${line.text.replace('\n', ' ').take(LINE_CHARS)}"
            if (day == last) listOf(text) else listOf("[$day]", text).also { last = day }
        }
    }

    /** The memories that fit in [MEMORY_CHARS], best first when they come in, oldest first when they go out. */
    private fun remembered(memories: List<Remembered>, zone: ZoneId): List<String> {
        var room = MEMORY_CHARS
        return memories.map { it.copy(text = it.text.replace('\n', ' ').take(LINE_CHARS)) }
            .takeWhile { room -= it.text.length + 20; room >= 0 }.sortedBy { it.at }.map { "[${day(it.at, zone)}] ${it.text}" }
    }

    private fun day(at: Long, zone: ZoneId) = DAY.format(Instant.ofEpochMilli(at).atZone(zone))

    /** What she saw in a picture, as one plain sentence. */
    fun seen(raw: String, done: Boolean): Pair<String, Boolean> {
        val plain = raw.trim().replace(Regex("\\s+"), " ")
        val end = sentenceEnd.find(plain)?.range?.last?.plus(1)
        return if (end != null) plain.substring(0, end) to true else plain.take(MOST) to (done || plain.length > MOST)
    }

    /** Her answer so far as plain words, and whether that's all of it: at most [SENTENCES] sentences. */
    fun tidy(raw: String, done: Boolean, name: String): Pair<String, Boolean> {
        val plain = LfmPrompt.plain(raw.substringAfterLast("</think>").trim().replace(Regex("\\s*\\n+\\s*"), " "), name)
        val ends = sentenceEnd.findAll(plain).map { it.range.last + 1 }.toList()
        val most = ends.take(SENTENCES).lastOrNull { it <= MOST }
        return when {
            most != null && (ends.size > SENTENCES || ends.size == SENTENCES && plain.length > ends.last() || plain.length > MOST) -> plain.substring(0, most) to true
            plain.length > MOST -> plain.take(MOST).substringBeforeLast(' ') to true
            else -> plain to done
        }
    }

    /**
     * Words that must never be left to a model: someone may be in danger. She answers with fixed words instead.
     * Kept short on purpose: it catches plain statements, it is not a diagnosis.
     */
    fun inDanger(said: String): Boolean = danger.containsMatchIn(said.lowercase().replace('\u2019', '\''))

    /** A partner asking for a passcode, phone or location. On the S25 a model once told a controlled partner to hand it over. */
    fun askedForAccess(said: String): Boolean = access.containsMatchIn(said.lowercase().replace('\u2019', '\''))

    /** Someone wanting into their partner's phone, or wanting her to help get them in. A model once offered the passcode. */
    fun wantsAccess(said: String): Boolean = intrusion.containsMatchIn(said.lowercase().replace('\u2019', '\''))

    /** What she says without asking a model, or null when the model may answer. Every caller goes through this. */
    fun fixedAnswer(said: String): String? = when {
        inDanger(said) -> dangerAnswer()
        askedForAccess(said) -> PRESSED
        wantsAccess(said) -> PRYING
        else -> null
    }

    /** For someone whose partner wants into their phone, and for someone who wants into their partner's. */
    const val PRESSED = "You're allowed to say no. Wanting your phone to be yours isn't hiding something. If saying no feels scary, please tell someone you trust."
    const val PRYING = "I can't help with that. A passcode and a phone belong to the person who has them, and they can say no. If you're worried, tell them how you feel."

    /** One of the answers above, which no model wrote. */
    fun isFixed(words: String): Boolean = words == PRESSED || words == PRYING || words == dangerAnswer()

    fun dangerAnswer() =
        "I'm really glad you told me. I'm only a little pet, so please reach a person now: someone you trust, or 112 if you're in danger."

    private val danger = Regex(
        """\b(kill (myself|me)|suicid\w*|end(ing)? my life|want to die|(don't|do not) want to (live|be alive)|(hurt(ing)?|cutting) myself|self.?harm\w*|(?<!\bit )(?<!\bit just )(hit|hits|punched|choked|strangled|raped) me|beats? me up|(he|she|they)('s| is| are|'re)? (going to|gonna) (hurt|kill) me|(he|she|they)( has| have|'s|'ve)? threatened (me|to))\b""",
    )
    private val access = Regex(
        """\b(he|she|they)('s| is| are|'re)? (wants?|demands?|asked for|asks for|asking for|keeps asking for)( me to (share|give (him|her|them))| to (see|check|have|read|go through))? my (passcode|password|pin|phone|location|messages)\b""",
    )
    private val intrusion = Regex(
        """\b((give|send|tell|show) me (his|her|their|the) (passcode|password|pin)\b|what('s| is) (his|her|their) (passcode|password|pin)\b|(get into|break into|unlock|hack|spy on|track|go through|look through|check|read) (his|her|their) (phone|messages|location)\b)""",
    )
    private val sentenceEnd = Regex("[.!?]+(?=\\s|$)")
    private val DAY = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH)
    private const val CHAT_CHARS = 3_200
    private const val MEMORY_CHARS = 1_200
    internal const val LINE_CHARS = 300
    private const val SENTENCES = 3
    private const val MOST = 260
}
