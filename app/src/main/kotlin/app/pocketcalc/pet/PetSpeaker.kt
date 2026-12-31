package app.pocketcalc.pet

import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random

/** What the pet's voice needs from a model: PetModel on the phone, a fake in tests. */
interface PetGenerator {
    /** The raw reply, or null if it failed or was stopped. */
    fun generate(prompt: String, grammar: String, seed: Int): String?

    /**
     * As [generate], and hands [soFar] the reply so far after every token, on the generating thread; when it answers
     * false the reply ends there (null). A model that can't stream hands it the whole reply once, at the end.
     */
    fun generateStreaming(prompt: String, grammar: String, seed: Int, soFar: (String) -> Boolean): String? =
        generate(prompt, grammar, seed)?.takeIf { soFar(it) }

    /** Stops [generate] soon. Any thread. */
    fun cancel()

    /** Lets [generate] run again after [cancel]. */
    fun resume()
}

/** Something that happened, from this phone's point of view, in the model's words (PetLines.event). */
data class Heard(
    val type: String,
    val by: String,
    /** When it happened: for the partner's events, when they did it, not when it arrived. */
    val at: Long,
    val state: PetState,
    val names: Names,
    val online: String,
    /** The chat's mood (PetBrain.CHAT_MOODS), or null when nothing stands out or she isn't allowed to notice. */
    val chat: String? = null,
)

/** Where a line came from. SKIPPED: a newer event came while this one waited, so she says nothing for it. */
enum class Source { MODEL, RETRIED, FALLBACK, SOS, SKIPPED }

/** What the pet says (null: nothing fits, keep the animation and stay quiet), how it came about, and the input it answered. */
data class Spoken(val reply: PetReply?, val source: Source, val rejected: List<Rejection>, val input: String?)

/**
 * Turns one event into one line. The model gets two tries, both within [timeoutMs]; when it's missing, too slow or
 * fails twice, a built-in line takes its place. SOS never reaches the model or the memory. Not thread-safe: call it
 * from one thread, the same one that owns the memory.
 *
 * The model writes on its own thread and is only ever waited on with a deadline, so a stuck model can't block the
 * pet: at the timeout she says a built-in line, and if the model doesn't stop when asked it is never used again
 * until the app restarts ([modelStalled]).
 *
 * Live words (speak's onWords): her words are shown while the model is still writing, a whole sentence at a time,
 * each checked before it's shown. Then [timeoutMs] is how long the first words may take; once they're showing she
 * gets [writeOnMs] more to finish. A sentence that fails the checks ends the line there: before anything was shown
 * that's a failed try, after that she just says what was already shown.
 */
class PetSpeaker(
    private val prompt: PetPrompt,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: Random = Random.Default,
    private val timeoutMs: Long = REPLY_TIMEOUT_MS,
    private val graceMs: Long = STOP_GRACE_MS,
    private val writeOnMs: Long = WRITE_ON_MS,
) {
    private val lastLines = ArrayDeque<String>()
    private val recent = ArrayDeque<String>()
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "pet-model").apply { isDaemon = true } }

    /**
     * One line for [h]. Blocks while the model writes, at most about [timeoutMs]. [model] is null while it's missing or
     * still loading, and then a built-in line comes at once. [memory] is null until the vault is open.
     *
     * [wanted] turns false when a newer event takes over; that event then calls [PetGenerator.cancel]. It's checked
     * only after [PetGenerator.resume], so a cancel can't slip in between and be lost: the event is still logged in
     * the memory, but nothing is said for it (SKIPPED), not even a built-in line.
     *
     * [onWords], when given, gets her checked words so far while the model writes (each call the whole line so far),
     * on the model's thread.
     */
    fun speak(
        h: Heard, model: PetGenerator?, memory: PetMemory?, disliked: Collection<String> = emptyList(),
        wanted: () -> Boolean = { true }, keeper: PetKeeper? = null, onWords: ((String) -> Unit)? = null,
    ): Spoken {
        if (h.type in PetBrain.SOS) return Spoken(PetLines.sos(prompt, h.type, h.names, random), Source.SOS, emptyList(), null)

        val now = clock()
        // Snapshot under the keeper lock, then release it before native inference. Shared care
        // already has a canonical timestamp in the committed event, even when the screen is closed.
        fun recall(m: PetMemory): Pair<String?, List<String>> {
            val block = m.build(h.type, now)
            if (keeper == null || Care.entries.none { PetLines.event(it) == h.type }) m.log(h.type, h.by, h.at)
            return block to m.likes()
        }
        val snapshot = keeper?.withMemory(::recall) ?: memory?.let(::recall)
        val block = snapshot?.first
        val s = h.state
        val time = PetBrain.timeOfDay(Instant.ofEpochMilli(now).atZone(zone).hour)
        val hunger = PetLines.hunger(PetLines.full(s))
        val input = PetLines.input(s, h.names, time, h.online, h.type, h.by, recent.toList(), block, h.chat)
        remember(recent, h.type, RECENT_EVENTS)
        val allowed = PetRules.allowed(h.type, time, hunger, s.happiness, s.energy, s.bond, h.chat)
        val check = PetLines.Check(
            h.type, s.streak, time, hunger, s.energy, block, lastLines.toList(), disliked,
            ownWords = listOfNotNull(s.name, h.names.you, h.names.partner) + snapshot?.second.orEmpty(),
        )

        val rejected = ArrayList<Rejection>()
        var reply: PetReply? = null
        if (model != null && !modelStalled) {
            val text = PetBrain.prompt(prompt.system, input)
            val grammar = PetRules.grammar(prompt.grammar, allowed)
            val deadline = System.nanoTime() + timeoutMs * 1_000_000
            model.resume()
            for (attempt in 0 until ATTEMPTS) {
                if (!wanted()) break
                val left = (deadline - System.nanoTime()) / 1_000_000
                if (left <= 0) {
                    rejected += Rejection.TIMEOUT   // no time left for the retry
                    break
                }
                val seed = random.nextInt()
                // Live words: what's been checked and shown on this try, and the check that ended it early, if one did.
                val shown = AtomicReference("")
                val cutBy = AtomicReference<Rejection?>(null)
                val job = writer.submit<String?> {
                    if (onWords == null) model.generate(text, grammar, seed)
                    else model.generateStreaming(text, grammar, seed) { soFar -> show(soFar, check, shown, cutBy, onWords) }
                }
                var late = false
                var raw: String? = null
                try {
                    raw = job.get(left, TimeUnit.MILLISECONDS)
                } catch (e: TimeoutException) {
                    late = true
                } catch (failed: ExecutionException) {
                    Unit
                }
                if (late && shown.get().isNotEmpty()) {
                    // Her words are already showing: let her finish the line, within reason.
                    late = false
                    try {
                        raw = job.get(writeOnMs, TimeUnit.MILLISECONDS)
                    } catch (e: TimeoutException) {
                        late = true
                    } catch (failed: ExecutionException) {
                        Unit
                    }
                }
                if (late) {
                    model.cancel()
                    try {
                        job.get(graceMs, TimeUnit.MILLISECONDS)
                    } catch (stuck: TimeoutException) {
                        // It didn't stop when asked: stuck. Never wait on it again until the app restarts.
                        modelStalled = true
                    } catch (failed: ExecutionException) {
                        Unit
                    }
                    if (shown.get().isNotEmpty()) reply = PetReply(shown.get(), allowed.moods.first(), allowed.anims.first(), "")
                    else rejected += Rejection.TIMEOUT
                    break
                }
                val words = shown.get()
                val cut = cutBy.get()
                if (raw == null && cut != null && words.isNotEmpty()) {
                    // A later sentence failed the checks: she says what was already shown.
                    reply = PetReply(words, allowed.moods.first(), allowed.anims.first(), "")
                    break
                }
                val why = when {
                    raw != null && words.isNotEmpty() -> null   // shown sentence by sentence, each one checked
                    raw != null -> PetLines.rejection(raw, check)
                    else -> cut ?: Rejection.NO_REPLY
                }
                if (why == null) {
                    reply = PetBrain.parse(raw!!) ?: PetReply(words, allowed.moods.first(), allowed.anims.first(), "")
                    break
                }
                rejected += why
            }
        }

        if (reply == null && !wanted()) return Spoken(null, Source.SKIPPED, rejected, input)
        val spoken = if (reply != null) {
            Spoken(reply, if (rejected.isEmpty()) Source.MODEL else Source.RETRIED, rejected, input)
        } else {
            // Her lively built-in lines (marked *) wait while she's tired, and while the chat is tense or low: her body is quiet then too.
            val calm = PetLines.tired(time, s.energy) || h.chat == "tense" || h.chat == "low"
            val line = PetLines.fallback(
                prompt.fallback, h.type, h.by, h.names, s.streak, s.species.id, calm, lastLines.toList(), disliked, random,
            )
            Spoken(line?.let { PetReply(it, allowed.moods.first(), allowed.anims.first(), "") }, Source.FALLBACK, rejected, input)
        }
        spoken.reply?.let { remember(lastLines, it.say, LAST_LINES) }
        return spoken
    }

    /**
     * The reply so far, while the model writes: shows its newly finished sentences if they pass the checks, and
     * answers false (stop writing) when they don't.
     */
    private fun show(
        soFar: String, check: PetLines.Check, shown: AtomicReference<String>, cutBy: AtomicReference<Rejection?>,
        onWords: (String) -> Unit,
    ): Boolean {
        val (words, finished) = PetText.say(soFar) ?: return true
        val ready = PetText.ready(words, finished)
        if (ready.length <= shown.get().length) return true
        // Live words skip the whole-line repeat check (a part can't be judged as one), so before anything shows, her
        // opening is checked against what she said lately: a line she just said isn't started over again.
        val rejected = PetLines.wordsRejection(ready, check, repeats = false)
            ?: Rejection.REPEAT.takeIf { shown.get().isEmpty() && PetLines.repeatsLately(ready, check) }
        rejected?.let { why ->
            cutBy.set(why)
            return false
        }
        shown.set(ready)
        onWords(ready)
        return true
    }

    /** Forgets the recent lines and events. */
    fun clear() {
        lastLines.clear()
        recent.clear()
    }

    private fun remember(list: ArrayDeque<String>, item: String, keep: Int) {
        list.addLast(item)
        while (list.size > keep) list.removeFirst()
    }

    companion object {
        /**
         * How long the model may take, both tries together, before a built-in line is shown instead. Mochi's screen
         * uses PetTalk.WORDS_WITHIN_MS.
         */
        const val REPLY_TIMEOUT_MS = 5_000L

        /** The first try, and one retry. */
        const val ATTEMPTS = 2

        /** After the timeout, how long a model gets to stop when asked before it counts as stuck. */
        const val STOP_GRACE_MS = 1_000L

        /** Live words: once the first words are showing, how much longer she may take to finish the line. */
        const val WRITE_ON_MS = 12_000L

        /** A model got stuck: until the app restarts, the pet says only her built-in lines. */
        @Volatile
        var modelStalled = false
            internal set

        private const val LAST_LINES = 10
        private const val RECENT_EVENTS = 3
    }
}
