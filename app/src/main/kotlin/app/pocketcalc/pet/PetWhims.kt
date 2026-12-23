package app.pocketcalc.pet

import kotlin.random.Random

/** Why she might say something. */
enum class Prompted { TOUCH, PARTNER, FIRST, MILESTONE, SOS }

/**
 * What keeps Mochi from being predictable, in one place so it can be tested: what she gets up to on her own, when
 * one of her rare moments happens, and when she talks. Her moves also vary a little every time (BunnyMotion).
 */
class PetWhims(private val random: Random = Random.Default) {
    private var lastRare: Rare? = null

    /** On about 1 in [RARE_ODDS] interactions, one of her rare moments, never the same one twice in a row; else null. */
    fun rareMoment(): Rare? {
        if (random.nextInt(RARE_ODDS) != 0) return null
        val choices = Rare.entries.filter { it != lastRare }
        return choices[random.nextInt(choices.size)].also { lastRare = it }
    }

    /** Whether she says something: on about 1 in [TALK_ODDS] touches, and always for partner events, firsts, milestones and SOS. */
    fun speaks(why: Prompted): Boolean = why != Prompted.TOUCH || random.nextInt(TALK_ODDS) == 0

    /** An idle activity that suits the hour, how much energy she has and her mood. */
    fun idle(hour: Int, energy: Int, mood: Mood): Idle {
        val time = PetBrain.timeOfDay(hour)
        val late = time == "late_night" || time == "night"
        val tired = energy < 30 || mood == Mood.SLEEPY
        val lively = energy >= 65 && (mood == Mood.PLAYFUL || mood == Mood.EXCITED || mood == Mood.HAPPY)
        fun weight(idle: Idle): Float = when (idle) {
            Idle.NAP -> if (tired || time == "late_night") 6f else if (late) 2f else 0.2f
            Idle.STRETCH -> if (time == "morning") 3f else if (tired) 1.5f else 0.6f
            Idle.GROOM -> if (time == "morning" || time == "evening") 2f else 1f
            Idle.HOP_ABOUT -> if (lively && !late) 3f else if (tired) 0.1f else 0.6f
            Idle.HUM -> if (mood == Mood.HAPPY || mood == Mood.LOVING) 2.5f else if (time == "evening") 1.5f else 0.8f
            Idle.CURIOUS -> 1.5f
            Idle.DAYDREAM -> if (mood == Mood.CALM || mood == Mood.SAD || mood == Mood.LOVING) 2.5f else 1f
            Idle.SNACK_HUNT -> if (mood == Mood.HUNGRY) 8f else 0.15f
        }
        var pick = random.nextFloat() * Idle.entries.sumOf { weight(it).toDouble() }.toFloat()
        for (idle in Idle.entries) {
            pick -= weight(idle)
            if (pick <= 0f) return idle
        }
        return Idle.CURIOUS
    }

    /** How long she keeps at one activity before picking again: 2 to 4 minutes. */
    fun idleMillis(): Long = 120_000L + random.nextLong(120_001L)

    companion object {
        const val RARE_ODDS = 30
        const val TALK_ODDS = 3
    }
}
