package app.pocketcalc.pet

import java.time.ZoneId
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher

/**
 * Mochi's words on her screen. Her body reacts at once (the screen plays a move first); the words follow when
 * they're ready: the AI brain (PetModelHost) writes them, and if nothing comes within [WORDS_WITHIN_MS], or the
 * brain is missing or fails, a built-in line is said instead (PetSpeaker). SOS never reaches the brain. Her memory
 * stays in the vault (PetKeeper); nothing she says is logged. One line at a time, on its own thread.
 */
class PetTalk(prompt: PetPrompt, zone: ZoneId = ZoneId.systemDefault()) {
    private val speaker = PetSpeaker(prompt, zone, timeoutMs = WORDS_WITHIN_MS)
    private val thread = Executors.newSingleThreadExecutor { Thread(it, "pet-talk").apply { isDaemon = true } }
    /** Run [line] on this. */
    val dispatcher = thread.asCoroutineDispatcher()

    /** One line for [heard], with her memory from [keeper] (null: none, as in Bunny lab). Blocks up to ~4 s. */
    fun line(heard: Heard, keeper: PetKeeper?): Spoken =
        keeper?.withMemory { speaker.speak(heard, PetModelHost, it) } ?: speaker.speak(heard, PetModelHost, null)

    fun close() {
        dispatcher.close()
    }

    companion object {
        /** No words from the brain by then: a built-in line instead. */
        const val WORDS_WITHIN_MS = 4_000L
    }
}

/**
 * An SOS was sent or received a little while ago: Mochi stays calm and plain (no playful moves, no rare moments, no
 * hearts), and her words come only from the built-in SOS lines. Process-wide, in memory only.
 */
object SosCalm {
    /** How long she stays calm after an SOS. */
    const val CALM_MS = 30 * 60_000L

    @Volatile private var until = 0L
    @Volatile var last: PetCue? = null
        private set

    fun raise(cue: PetCue, now: Long = System.currentTimeMillis()) {
        last = cue
        until = now + CALM_MS
    }

    fun active(now: Long = System.currentTimeMillis()): Boolean = now < until

    /** Moves allowed while calm: nothing playful. */
    fun allows(anim: Anim): Boolean = anim == Anim.LOOK_AROUND || anim == Anim.NUZZLE

    internal fun clear() {
        until = 0L
        last = null
    }
}
