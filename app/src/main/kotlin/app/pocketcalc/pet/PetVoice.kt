package app.pocketcalc.pet

import kotlin.random.Random

/** How the pet moves when it reacts. Same names as the pet brain's output. */
enum class Anim(val id: String) {
    BOUNCE("bounce"), JUMP("jump"), SPIN("spin"), WIGGLE("wiggle"), DANCE("dance"), NUZZLE("nuzzle"),
    BLUSH("blush"), HEART_EYES("heart_eyes"), WAVE("wave"), EAT("eat"), YAWN("yawn"), SLEEP("sleep"),
    CRY("cry"), HIDE("hide"), LOOK_AROUND("look_around");

    companion object {
        fun of(id: String?): Anim? = entries.firstOrNull { it.id == id }
    }
}

/** What happened, from this phone's point of view. Same names as the pet brain's input. */
enum class PetCue(val id: String) {
    OPENED_APP("opened_app"), FED("fed"), PLAYED("played"), HUGGED("hugged"), PETTED("petted"), POKED("poked"),
    TICKLED("tickled"), MESSAGE_RECEIVED("message_received"), PARTNER_CAME_ONLINE("partner_came_online"),
    LONG_ABSENCE("long_absence"), STREAK_MILESTONE("streak_milestone"), GOODNIGHT("goodnight"),
    GOOD_MORNING("good_morning"), LEVEL_UP("level_up"), HUNGRY("hungry"), SLEEPY("sleepy"),
    SOS_RECEIVED("sos_received"), SOS_SENT("sos_sent"),
    // The chat between you turned tense, and later sweet again (ChatMood): never kept in her memory.
    CHAT_TENSE("chat_tense"), MADE_UP("made_up"),
}

/** Who caused the cue. */
enum class By(val id: String) { YOU("you"), PARTNER("partner"), NONE("none") }

data class PetLine(val say: String, val mood: Mood, val anim: Anim, val emote: String)

/**
 * Gives the pet its voice. [RuleBrain] is built in; an on-device language model can take its place
 * with the same input (state + one cue) and the same reply.
 */
interface PetVoice {
    fun react(state: PetState, cue: PetCue, by: By, hour: Int, recent: List<String>): PetLine
}

/** Hand-written lines, picked to fit the cue, who did it and how the pet feels. Never repeats a recent line. */
class RuleBrain(private val random: Random = Random.Default) : PetVoice {
    override fun react(state: PetState, cue: PetCue, by: By, hour: Int, recent: List<String>): PetLine {
        val mood = state.mood(hour)
        val (lines, reply) = when (cue) {
            PetCue.FED -> when {
                by == By.PARTNER -> listOf("Your partner fed me! Yum yum!", "Snack from your partner! Best day!", "Tummy happy! Your partner fed me.") to Triple(Mood.HAPPY, Anim.EAT, "🍓")
                state.hunger > 60 -> listOf("Finally, food! Thank you!", "I was SO hungry. You're my hero!", "Nom nom nom… more please?") to Triple(Mood.EXCITED, Anim.EAT, "🍓")
                else -> listOf("Yummy! Thank you!", "Nom nom! Tasty!", "Mmm, my favourite!") to Triple(Mood.HAPPY, Anim.EAT, "🍓")
            }
            PetCue.PLAYED -> when {
                state.energy < 25 -> listOf("So fun… but I'm getting sleepy.", "One more… *yawn*… maybe later?") to Triple(Mood.SLEEPY, Anim.YAWN, "💤")
                by == By.PARTNER -> listOf("Your partner played with me! Wheee!", "We played tag! Your partner is fast!") to Triple(Mood.PLAYFUL, Anim.DANCE, "🎾")
                else -> listOf("Wheee! Again, again!", "Catch! Haha, I win!", "Best game ever!") to Triple(Mood.PLAYFUL, Anim.JUMP, "🎾")
            }
            PetCue.HUGGED -> when (by) {
                By.PARTNER -> listOf("Your partner just hugged me! Hug them back?", "Warm hug from your partner!", "Your partner says hi with a hug!") to Triple(Mood.LOVING, Anim.NUZZLE, "💕")
                else -> listOf("Squeeeze! I love hugs!", "Warm and cozy… don't let go!", "Hugs make me float!") to Triple(Mood.LOVING, Anim.HEART_EYES, "💕")
            }
            PetCue.PETTED -> listOf("Hehe, that's the spot!", "Soft pats… so nice.", "More pats please!") to Triple(Mood.HAPPY, Anim.NUZZLE, "✨")
            PetCue.POKED -> listOf("Hey! Hehe!", "Boop!", "That tickles!", "Eep!") to Triple(Mood.PLAYFUL, Anim.WIGGLE, "")
            PetCue.TICKLED -> listOf("Hahaha stop! No, don't stop!", "Tickle attack! Hehe!") to Triple(Mood.PLAYFUL, Anim.WIGGLE, "😆")
            PetCue.MESSAGE_RECEIVED -> listOf("Ooh, a message from your partner!", "Your partner's thinking of you!") to Triple(Mood.EXCITED, Anim.BOUNCE, "💌")
            PetCue.PARTNER_CAME_ONLINE -> listOf("Your partner's here! Yay!", "Look who's online!") to Triple(Mood.EXCITED, Anim.WAVE, "👋")
            PetCue.LONG_ABSENCE -> listOf("You're back! I missed you!", "Yay, you came! I saved you a spot.") to Triple(Mood.EXCITED, Anim.JUMP, "🥺")
            PetCue.STREAK_MILESTONE -> listOf("${state.streak} days together! You two are amazing!", "Streak power! ${state.streak} days!") to Triple(Mood.EXCITED, Anim.DANCE, "🔥")
            PetCue.LEVEL_UP -> listOf("Level ${state.level}! I'm growing up thanks to you two!", "Look, level ${state.level}! All that love is working!", "Level up! You two are the best!") to Triple(Mood.EXCITED, Anim.SPIN, "🌱")
            PetCue.GOODNIGHT -> listOf("Goodnight… sweet dreams…", "Time to sleep… *yawn*") to Triple(Mood.SLEEPY, Anim.SLEEP, "🌙")
            PetCue.GOOD_MORNING -> listOf("Good morning! Breakfast?", "Rise and shine!") to Triple(Mood.HAPPY, Anim.WAVE, "☀️")
            PetCue.HUNGRY -> listOf("My tummy is rumbling…", "Is it snack time? Please?") to Triple(Mood.HUNGRY, Anim.LOOK_AROUND, "🍓")
            PetCue.SLEEPY -> listOf("So… sleepy…", "Can we nap a little?") to Triple(Mood.SLEEPY, Anim.YAWN, "💤")
            // Never playful here.
            PetCue.CHAT_TENSE -> listOf("Soft voices, please? I'm right here.", "Hug break? I'll wait right here.", "Can we all be gentle for a bit?") to Triple(Mood.WORRIED, Anim.NUZZLE, "💛")
            PetCue.MADE_UP -> listOf("You two are sweet again! My ears are so happy.", "Yay, cuddles are back!", "That's better! I love it when you're cozy.") to Triple(Mood.HAPPY, Anim.DANCE, "💕")
            PetCue.SOS_RECEIVED -> listOf("I'm right here. Check the map and reach them now.") to Triple(Mood.WORRIED, Anim.LOOK_AROUND, "")
            PetCue.SOS_SENT -> listOf("Help is on the way. Your partner can see where you are.") to Triple(Mood.WORRIED, Anim.LOOK_AROUND, "")
            PetCue.OPENED_APP -> opening(state, mood)
        }
        val fresh = lines.filterNot { it in recent }.ifEmpty { lines }
        return PetLine(fresh[random.nextInt(fresh.size)], reply.first, reply.second, reply.third)
    }

    private fun opening(state: PetState, mood: Mood): Pair<List<String>, Triple<Mood, Anim, String>> = when (mood) {
        Mood.HUNGRY -> listOf("Hi! My tummy is empty…", "Food? Pretty please?") to Triple(Mood.HUNGRY, Anim.LOOK_AROUND, "🍓")
        Mood.SLEEPY -> listOf("*yawn* Hi there…", "Sleepy hello…") to Triple(Mood.SLEEPY, Anim.YAWN, "💤")
        Mood.SAD -> listOf("I missed you! Play with me?", "Hi… can I have a hug?") to Triple(Mood.SAD, Anim.LOOK_AROUND, "🥺")
        Mood.LOVING -> listOf("Hi! I love you two!", "You're here! My favourite person!") to Triple(Mood.LOVING, Anim.HEART_EYES, "💖")
        else -> listOf("Hi! I'm ${state.name}!", "Yay, you're here!", "Hello hello!") to Triple(Mood.HAPPY, Anim.WAVE, "👋")
    }
}
