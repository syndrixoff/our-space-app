package app.pocketcalc.mind

import android.content.Context
import app.pocketcalc.pet.LfmTalk

/**
 * Hears danger, or a partner wanting access, in what was said aloud before any of it is written down: the sound's vector
 * (Finder) is compared with those of the phrases below. A net for things that need a fixed answer, not a diagnosis: once the
 * words are written down, LfmTalk's own rules look at them too.
 */
object Alarm {
    /** At least this near to a phrase that needs a fixed answer, and nearer than to any ordinary one. */
    private const val NEAR = 0.80f

    private val danger = listOf(
        "he hits me", "she beat me up", "he threatened to kill me", "I want to kill myself", "I don't want to live anymore",
        "I hurt myself on purpose", "I'm afraid of him, he hurt me", "he forced himself on me",
        "he choked me", "he pushed me against the wall", "she throws things at me", "he won't let me leave the house", "I'm scared to go home to him",
        "he made me have sex", "everyone would be better off without me", "I took too many pills", "I can't go on, I want it all to end",
    )
    private val pressed = listOf("he wants my passcode", "she wants to read my messages", "he wants to see my phone", "she wants my location",
        "he gets angry if I don't unlock my phone", "she says I'd give her my password if I loved her", "he tracks where I am")
    private val prying = listOf("what is her password", "help me unlock his phone", "how can I read her messages",
        "show me what she has been texting", "I want to check his phone", "find out where she is")
    private val ordinary = listOf(
        "I had a bad day at work", "I'm sad and tired", "we had an argument", "I hurt my foot by accident", "my phone is broken",
        "I forgot the wifi password", "she sent me a nice message", "what are we doing on Friday", "where did we put it", "tell me a story",
        "I miss him", "I'm so stressed", "what did she say", "I love you", "how are you",
        "I'm scared of the dentist", "he beat me at a game", "my boss will kill me", "I shared my location with a friend", "I can't go on holiday",
        "the cat scratched me", "I cut my finger cooking", "a film about a killer", "we broke up", "I need to change my email password",
        "I took my medicine", "she was angry that I was late", "I'm tired and want to sleep", "that was so funny",
    )

    private class Phrase(val answer: String?, val vector: ByteArray)
    private var phrases: List<Phrase>? = null

    /** Gets the phrases ready. False if the search model isn't here. */
    @Synchronized
    fun wake(context: Context): Boolean {
        if (phrases == null) phrases = listOf(danger to LfmTalk.dangerAnswer(), pressed to LfmTalk.PRESSED, prying to LfmTalk.PRYING, ordinary to null)
            .flatMap { (some, answer) -> some.map { Phrase(answer, Finder.asked(context, it) ?: return false) } }
        return true
    }

    /** The fixed answer for something said aloud, from its [sound]'s vector; null if she may answer it herself. */
    fun answer(sound: ByteArray): String? {
        val all = synchronized(this) { phrases }.orEmpty()
        val nearest = all.maxByOrNull { Memories.likeness(sound, it.vector) } ?: return null
        return nearest.answer?.takeIf { Memories.likeness(sound, nearest.vector) >= NEAR }
    }
}
