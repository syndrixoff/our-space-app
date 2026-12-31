package app.pocketcalc.pet

import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.asCoroutineDispatcher

/**
 * Mochi's words on her screen. Her body reacts at once (the screen plays a move first); the words follow as the AI
 * brain (PetModelHost) writes them, a checked sentence at a time, and if no words come within [WORDS_WITHIN_MS], or
 * the brain is missing or fails, a built-in line is said instead (PetSpeaker). SOS never reaches the brain. Her memory
 * stays in the vault (PetKeeper); nothing she says is logged. One line at a time, on its own thread; the newest
 * event wins, so quick taps don't pile up behind the brain.
 */
class PetTalk(prompt: PetPrompt, zone: ZoneId = ZoneId.systemDefault()) {
    private val speaker = PetSpeaker(prompt, zone, timeoutMs = WORDS_WITHIN_MS)
    private val thread = Executors.newSingleThreadExecutor { Thread(it, "pet-talk").apply { isDaemon = true } }
    private val newest = AtomicInteger()
    /** Run [line] on this. */
    val dispatcher = thread.asCoroutineDispatcher()

    /**
     * An event wants words: its turn, for [line]. Call it when the event happens. Any older event still waiting for
     * words stays quiet, and the brain stops writing for it.
     */
    fun next(): Int {
        val turn = newest.incrementAndGet()
        // After marking the turn: the older line checks for it after resuming the brain, so this stop can't be lost.
        PetModelHost.cancel()
        return turn
    }

    /** True until a newer event has called [next]. */
    fun isNewest(turn: Int): Boolean = newest.get() == turn

    /**
     * One line for [heard], with her memory from [keeper] (null: none, as in Bunny lab). Blocks until it's done: up to
     * ~7 s for the first words, longer while they're showing. [onWords] gets the words so far as they're written.
     */
    fun line(heard: Heard, keeper: PetKeeper?, turn: Int, onWords: ((String) -> Unit)? = null): Spoken {
        val wanted = { isNewest(turn) }
        return speaker.speak(heard, PetModelHost, null, keeper = keeper, wanted = wanted, onWords = onWords)
    }

    fun close() {
        dispatcher.close()
    }

    companion object {
        /**
         * No words from the brain by then: a built-in line instead. With the 1.5B brain her first sentence takes ~4-5 s
         * on the vivo V2422 (reading the event ~3.5 s, then ~9 tokens a second); her bubble shows thinking dots meanwhile.
         */
        const val WORDS_WITHIN_MS = 7_000L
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

    /** While calm, only the SOS itself gets words: anything else (a feed, a tap, the chat) stays wordless. */
    fun mutes(cue: PetCue, now: Long = System.currentTimeMillis()): Boolean =
        active(now) && cue != PetCue.SOS_SENT && cue != PetCue.SOS_RECEIVED

    internal fun clear() {
        until = 0L
        last = null
    }
}
