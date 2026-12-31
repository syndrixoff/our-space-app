package app.pocketcalc.pet

import kotlin.random.Random
import org.json.JSONObject

/**
 * Mochi's words with an LFM model that was never tuned for her. The tuned brain reads the event as JSON and answers in
 * JSON; this one is told in plain English what happened and answers with just the line. The line is then put into the
 * same JSON shape, so every check on her words (PetLines, PetRules) runs exactly as before. No Android here.
 */
object LfmPrompt {
    /** The event's JSON out of PetBrain.prompt()'s chat text, or null if it isn't one. */
    fun event(prompt: String): JSONObject? {
        val from = prompt.indexOf(USER).takeIf { it >= 0 }?.plus(USER.length) ?: return null
        val to = prompt.indexOf(END, from).takeIf { it > 0 } ?: return null
        return runCatching { JSONObject(prompt.substring(from, to)) }.getOrNull()
    }

    fun system(e: JSONObject): String {
        val name = petName(e)
        val you = you(e)
        val partner = partner(e)
        return "You are $name, a baby ${e.getJSONObject("pet").getString("species")} kept as a pet by a couple, $you and $partner. " +
            "Each message says what just happened. Reply with the one short thing $name says to $you about it, as a cute pet would. " +
            "$name calls $you \"you\" and talks about $partner by name."
    }

    /**
     * A few moments and what she said, given to the model as earlier turns: it copies their voice far better than it
     * follows a description of it. Never the same event as now, or it would copy the words too.
     */
    fun examples(e: JSONObject, seed: Int): List<Pair<String, String>> {
        val now = e.getJSONObject("event").getString("type")
        val gentle = e.optString("chat").let { it == "tense" || it == "low" } || now == "chat_tense"
        return EXAMPLES.filter { it.type != now && (!gentle || it.quiet) }.shuffled(Random(seed)).take(SHOTS).map {
            happened(it.type, it.byPartner, you(e), partner(e), petName(e), 5) to it.says.replace("{partner}", partner(e))
        }
    }

    private class Example(val type: String, val byPartner: Boolean, val says: String, val quiet: Boolean = false)

    private const val SHOTS = 5
    private val EXAMPLES = listOf(
        Example("fed", false, "Crunchy carrots! You always know what I like."),
        Example("fed", true, "{partner} gave me the big carrot. I saved you a bite!"),
        Example("petted", false, "Right behind the ears, please. Oh, that's the spot."),
        Example("played", true, "{partner} threw the ball and I caught it with my nose!"),
        Example("tickled", false, "Hehehe, stop it! No wait, don't stop!"),
        Example("bathed", false, "There are bubbles in my ears! Do I smell like flowers?"),
        Example("poked", true, "{partner} booped my nose! I booped back."),
        Example("message_received", true, "Psst, {partner} wrote to you! Open it, open it!"),
        Example("long_absence", false, "You're back! I kept your spot warm."),
        Example("goodnight", false, "Sleep tight. I'll guard your dreams with my ears up.", true),
        Example("sleepy", false, "My eyes keep closing. Can I nap on your hand?", true),
        Example("chat_tense", false, "I'm right here. Want to hold my paw for a bit?", true),
        Example("made_up", false, "You two are smiling again! My ears went all floppy.", true),
        Example("hugged", false, "Hold me a bit longer. I can hear your heart.", true),
        Example("partner_came_online", true, "Look, {partner} is here too. Now it feels like home.", true),
    )

    fun user(e: JSONObject): String {
        val event = e.getJSONObject("event")
        val type = event.getString("type")
        val name = petName(e)
        val state = e.getJSONObject("state")
        return buildString {
            append(happened(type, event.getString("by") == "partner", you(e), partner(e), name, e.optInt("streak")))
            if (e.optJSONObject("memory")?.optString("now") == "first") append(" It is the very first time.")
            if (type != "sleepy" && type != "goodnight" && (e.getString("time") == "late_night" || state.getInt("energy") < 20)) append(" $name is sleepy.")
            if (type != "hungry" && type != "fed" && state.getInt("hunger") >= 85) append(" $name is hungry.")
            when (e.optString("chat")) {
                "tense" -> if (type != "chat_tense") append(" ${you(e)} and ${partner(e)} are a little upset, so $name is gentle.")
                "low" -> append(" Someone feels sad, so $name is gentle.")
            }
        }
    }

    private fun petName(e: JSONObject) = e.getJSONObject("pet").getString("name")
    private fun you(e: JSONObject) = e.optJSONObject("names")?.optString("you").orEmpty().ifEmpty { "the owner" }
    private fun partner(e: JSONObject) = e.optJSONObject("names")?.optString("partner").orEmpty().ifEmpty { "your partner" }

    private fun happened(type: String, byPartner: Boolean, you: String, partner: String, name: String, streak: Int): String {
        val who = if (byPartner) partner else you
        val other = if (byPartner) you else partner
        val text = when (type) {
            "opened_app" -> "$you came to see $name."
            "fed" -> "$who fed $name."
            "played" -> "$who played a game with $name."
            "hugged" -> "$who hugged $name."
            "petted" -> "$who petted $name."
            "poked" -> "$who poked $name."
            "tickled" -> "$who tickled $name."
            "bathed" -> "$who gave $name a bath."
            "message_sent" -> "$you sent $partner a message. $name has not read it."
            "message_received" -> "$partner sent $you a message. $name has not read it."
            "partner_typing" -> "$partner is typing a message to $you."
            "partner_came_online" -> "$partner came online."
            "both_online" -> "$you and $partner are both here with $name."
            "long_absence" -> "$you came back after a long time away. $name missed $you."
            "streak_milestone" -> "$you and $partner have cared for $name $streak days in a row. Time to celebrate!"
            "anniversary" -> "It is the anniversary of $you and $partner. Time to celebrate!"
            "good_morning" -> "It is morning and $you just woke up."
            "goodnight" -> "$who is going to bed. $name says good night."
            "level_up" -> "$name grew a little bigger."
            "hungry" -> "$name has an empty tummy and asks $you for food."
            "sleepy" -> "$name is getting very sleepy."
            "location_shared" -> "$who showed $other where they are on the map."
            "chat_tense" -> "$you and $partner are having a hard moment. $name comforts $you and takes no side."
            "made_up" -> "$you and $partner made up after a hard moment."
            else -> "$you is here with $name."
        }
        return text.replaceFirstChar { it.uppercase() }
    }

    /** The most a line may be: PetBrain.parse() refuses anything longer. */
    private const val MOST = 90
    private const val SENTENCES = 2
    private val stage = Regex("\\*[^*]*(\\*|$)")
    private val sentenceEnd = Regex("[.!?]+(?=\\s|$)")

    /** The words so far, and whether they're all there is to use: at most two sentences, on one line, plain. */
    fun tidy(raw: String, done: Boolean, petName: String): Pair<String, Boolean> {
        val start = raw.trimStart()
        val line = start.substringBefore('\n')
        val plain = plain(line, petName)
        val finished = done || line.length < start.length
        val ends = sentenceEnd.findAll(plain).map { it.range.last + 1 }.toList()
        val whole = ends.take(SENTENCES).lastOrNull { it <= MOST }
        return when {
            whole != null && (plain.length > MOST || ends.size >= SENTENCES && plain.length > ends[SENTENCES - 1]) -> plain.substring(0, whole) to true
            plain.length > MOST -> plain to true
            else -> (if (finished) plain.trimEnd() else plain) to finished
        }
    }

    /** Plain words only: no stage directions, quotes, emoji or name label. */
    fun plain(text: String, petName: String): String = buildString {
        for (c in stage.replace(text, "")) when {
            c == '\u2019' || c == '\u2018' -> append('\'')
            c == '"' || c == '\u201C' || c == '\u201D' || c == '\\' -> Unit
            c == '\u2014' || c == '\u2013' -> append(',')
            c == '\u2026' -> append("...")
            c.isSurrogate() || c.isISOControl() || c.category == CharCategory.OTHER_SYMBOL || c.category == CharCategory.NON_SPACING_MARK || c == '\u200D' -> Unit
            else -> append(c)
        }
    }.removePrefix("$petName:").replace(" ,", ",").replace(Regex("\\s+"), " ").trimStart()

    /** One reply's JSON around her words; mood and move are picked among those [grammar] allows for this event. */
    class Shape(grammar: String, seed: Int, private val petName: String) {
        private val random = Random(seed)
        private val mood = pick(grammar, "mood")
        private val anim = pick(grammar, "anim")

        /** The reply so far, and whether it's complete. */
        fun wrap(raw: String, done: Boolean): Pair<String, Boolean> {
            val (words, finished) = tidy(raw, done, petName)
            val open = "{\"say\":\"$words"
            return if (finished) "$open\",\"mood\":\"$mood\",\"anim\":\"$anim\",\"emote\":\"\"}" to true else open to false
        }

        private fun pick(grammar: String, rule: String): String =
            grammar.lineSequence().first { it.startsWith("$rule ::=") }.let { Regex("\"([^\"]+)\"").findAll(it).map { m -> m.groupValues[1] }.toList().random(random) }
    }

    private const val USER = "<|im_start|>user\n"
    private const val END = "<|im_end|>"
}
