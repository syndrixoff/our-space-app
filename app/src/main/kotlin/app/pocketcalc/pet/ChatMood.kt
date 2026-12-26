package app.pocketcalc.pet

import app.pocketcalc.together.Insights
import app.pocketcalc.together.Insights.Feeling

/** One message as the chat's mood needs it: whose, when, and the feelings in it (Insights.feelings), never its words. */
data class Felt(val fromMe: Boolean, val at: Long, val feelings: Set<Feeling>) {
    companion object {
        fun of(fromMe: Boolean, at: Long, text: String) = Felt(fromMe, at, Insights.feelings(text).keys)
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
        val upset = setOf(Feeling.ANGRY, Feeling.STRESS)
        val upsetMine = count(upset, from = true)
        val upsetTheirs = count(upset, from = false)
        val sad = count(setOf(Feeling.SAD))
        val love = count(setOf(Feeling.LOVE))
        val joy = count(setOf(Feeling.JOY))
        return when {
            // Upset words on both sides, more than the sweet ones.
            upsetMine >= 1 && upsetTheirs >= 1 && upsetMine + upsetTheirs >= 3 && upsetMine + upsetTheirs > love -> "tense"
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
        /** The one the pet's screen uses: it lasts while the app runs. */
        val shared = ChatWatch()
    }
}
