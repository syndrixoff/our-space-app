package app.pocketcalc.pet

import app.pocketcalc.together.Insights
import app.pocketcalc.together.Insights.Feeling

/** One message as the chat's mood needs it: whose, when, and the feelings in it (Insights.feelings), never its words. */
data class Felt(val fromMe: Boolean, val at: Long, val feelings: Set<Feeling>,
                val directed: Boolean = false, val external: Boolean = false) {
    companion object {
        // A pronoun by itself is not evidence of conflict. Keep only the flags, never the message.
        private val grievance = Regex(
            """\b(you (lied to me|ignored|broke my trust|hurt me|blamed me|didn't listen)|you (do not|don't) (care|listen|respect|understand)|stop (ignoring|blaming|yelling|interrupting|lying)|still hurt by you|nee (enna (ignore|hurt)|poi sonna)|enna mathikka)\b|நீ (என்னை மதிக்க|பொய் சொன்ன)|என்னை குறை சொல்லாத"""
        )
        private val directedAnger = Regex("""\b((angry|mad|upset|annoyed) (with|at) you|you (always|never)|un (mela|mele)|nee (eppavum|epovum))\b|உன் மேல|நீ எப்பவும்""")
        private val outside = Regex(
            """\b(work|office|meeting|deadline|client|manager|boss|coworker|teacher|exam\w*|traffic|landlord|referee|driver|train|bus|assignment|project|angry for you|velai|vela|padippu|office[ul]a)\b|வேலை|ஆபீஸ்|தேர்வு|பரீட்சை|அலுவலக|போக்குவரத்து|வீட்டுக்கார"""
        )
        fun of(fromMe: Boolean, at: Long, text: String): Felt {
            val feelings = Insights.feelings(text).keys
            val s = text.lowercase().replace('’', '\'')
            val direct = grievance.containsMatchIn(s) || (Feeling.ANGRY in feelings && directedAnger.containsMatchIn(s))
            return Felt(fromMe, at, feelings, direct, outside.containsMatchIn(s))
        }
    }
}

/**
 * The chat's mood over the last hour, as the pet may notice it: worked out on this phone from both sides' messages,
 * and only the one word (PetBrain.CHAT_MOODS) ever reaches her brain. Null when nothing stands out, or too little was
 * said to tell. Each message counts once for each feeling in it, so one long message can't tip it. No Android here.
 */
object ChatMood {
    const val WINDOW_MS = 60 * 60_000L
    private const val ENOUGH = 4

    fun of(messages: List<Felt>, now: Long): String? {
        val recent = messages.filter { it.at in (now - WINDOW_MS)..now }
        if (recent.size < ENOUGH) return null
        fun count(feelings: Set<Feeling>, from: Boolean? = null) =
            recent.count { (from == null || it.fromMe == from) && it.feelings.any { f -> f in feelings } }
        val upset = setOf(Feeling.ANGRY)
        val upsetMine = count(upset, from = true)
        val upsetTheirs = count(upset, from = false)
        val sad = count(setOf(Feeling.SAD))
        val love = count(setOf(Feeling.LOVE))
        val joy = count(setOf(Feeling.JOY))
        return when {
            // Two-sided anger can quiet the pet. Speaking about it needs stronger evidence.
            upsetMine >= 1 && upsetTheirs >= 1 && upsetMine + upsetTheirs > love &&
                (upsetMine + upsetTheirs >= 3 || recent.takeLast(4).filter { it.directed && Feeling.ANGRY in it.feelings }
                    .map { it.fromMe }.distinct().size == 2) && recent.takeLast(4).none { it.external } -> "tense"
            sad >= 2 && sad > joy + love -> "low"
            love >= 3 && love >= joy -> "loving"
            joy >= 3 -> "cheerful"
            else -> null
        }
    }
}

/**
 * When the pet speaks up about the chat: once when it turns tense (not again for [quietMs]), and once when it's
 * sweet again within [madeUpWithinMs] of being tense. Kept in memory only, never in the vault: nothing of a tense
 * chat is ever stored.
 */
class ChatWatch(private val quietMs: Long = 20 * 60_000L, private val madeUpWithinMs: Long = 3 * 60 * 60_000L) {
    private var last: String? = null
    private var tenseAt: Long? = null
    private var spokeAt = Long.MIN_VALUE / 2

    @Synchronized fun clear() {
        last = null
        tenseAt = null
        spokeAt = Long.MIN_VALUE / 2
    }

    /** The cue for a change of the chat's [mood], or null if there's nothing to say. */
    @Synchronized
    fun next(mood: String?, now: Long): PetCue? {
        val before = last
        last = mood
        return when {
            mood == "tense" -> {
                tenseAt = now
                if (before != "tense" && now - spokeAt >= quietMs) PetCue.CHAT_TENSE.also { spokeAt = now } else null
            }
            (mood == "loving" || mood == "cheerful") && tenseAt?.let { now - it <= madeUpWithinMs } == true -> {
                tenseAt = null
                spokeAt = now
                PetCue.MADE_UP
            }
            else -> null
        }
    }

    companion object {
        /** A chat cue can go stale between selection, animation and streamed words. */
        fun fits(cue: PetCue, mood: String?): Boolean = when (cue) {
            PetCue.MADE_UP -> mood == "loving" || mood == "cheerful"
            PetCue.CHAT_TENSE -> mood == "tense"
            else -> true
        }
    }
}
