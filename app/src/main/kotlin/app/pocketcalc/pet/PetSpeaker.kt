package app.pocketcalc.pet

import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.random.Random

/** What the pet's voice needs from a model: PetModel on the phone, a fake in tests. */
interface PetGenerator {
    /** The raw reply, or null if it failed or was stopped. */
    fun generate(prompt: String, grammar: String, seed: Int): String?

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
)

/** Where a line came from. */
enum class Source { MODEL, RETRIED, FALLBACK, SOS }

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
 */
class PetSpeaker(
    private val prompt: PetPrompt,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: Random = Random.Default,
    private val timeoutMs: Long = REPLY_TIMEOUT_MS,
    private val graceMs: Long = STOP_GRACE_MS,
) {
    private val lastLines = ArrayDeque<String>()
    private val recent = ArrayDeque<String>()
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "pet-model").apply { isDaemon = true } }

    /**
     * One line for [h]. Blocks while the model writes, at most about [timeoutMs]. [model] is null while it's missing or
     * still loading, and then a built-in line comes at once. [memory] is null until the vault is open.
     */
    fun speak(h: Heard, model: PetGenerator?, memory: PetMemory?, disliked: Collection<String> = emptyList()): Spoken {
        if (h.type in PetBrain.SOS) return Spoken(PetLines.sos(prompt, h.type, h.names, random), Source.SOS, emptyList(), null)

        val now = clock()
        val block = memory?.build(h.type, now)   // before log(): otherwise "first" and "rare" would be wrong
        memory?.log(h.type, h.by, h.at)
        val s = h.state
        val time = PetBrain.timeOfDay(Instant.ofEpochMilli(now).atZone(zone).hour)
        val hunger = PetLines.hunger(PetLines.full(s))
        val input = PetLines.input(s, h.names, time, h.online, h.type, h.by, recent.toList(), block)
        remember(recent, h.type, RECENT_EVENTS)
        val allowed = PetRules.allowed(h.type, time, hunger, s.happiness, s.energy, s.bond)
        val check = PetLines.Check(
            h.type, s.streak, time, hunger, s.energy, block, lastLines.toList(), disliked,
            ownWords = listOfNotNull(s.name, h.names.you, h.names.partner) + memory?.likes().orEmpty(),
        )

        val rejected = ArrayList<Rejection>()
        var reply: PetReply? = null
        if (model != null && !modelStalled) {
            val text = PetBrain.prompt(prompt.system, input)
            val grammar = PetRules.grammar(prompt.grammar, allowed)
            val deadline = System.nanoTime() + timeoutMs * 1_000_000
            model.resume()
            for (attempt in 0 until ATTEMPTS) {
                val left = (deadline - System.nanoTime()) / 1_000_000
                if (left <= 0) {
                    rejected += Rejection.TIMEOUT   // no time left for the retry
                    break
                }
                val seed = random.nextInt()
                val job = writer.submit<String?> { model.generate(text, grammar, seed) }
                val raw = try {
                    job.get(left, TimeUnit.MILLISECONDS)
                } catch (late: TimeoutException) {
                    model.cancel()
                    try {
                        job.get(graceMs, TimeUnit.MILLISECONDS)
                    } catch (stuck: TimeoutException) {
                        // It didn't stop when asked: stuck. Never wait on it again until the app restarts.
                        modelStalled = true
                    } catch (failed: ExecutionException) {
                        Unit
                    }
                    rejected += Rejection.TIMEOUT
                    break
                } catch (failed: ExecutionException) {
                    null
                }
                val why = if (raw != null) PetLines.rejection(raw, check) else Rejection.NO_REPLY
                if (why == null) {
                    reply = PetBrain.parse(raw!!)
                    break
                }
                rejected += why
            }
        }

        val spoken = if (reply != null) {
            Spoken(reply, if (rejected.isEmpty()) Source.MODEL else Source.RETRIED, rejected, input)
        } else {
            val line = PetLines.fallback(
                prompt.fallback, h.type, h.by, h.names, s.streak, s.species.id, PetLines.tired(time, s.energy),
                lastLines.toList(), disliked, random,
            )
            Spoken(line?.let { PetReply(it, allowed.moods.first(), allowed.anims.first(), "") }, Source.FALLBACK, rejected, input)
        }
        spoken.reply?.let { remember(lastLines, it.say, LAST_LINES) }
        return spoken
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
         * How long the model may take, both tries together, before a built-in line is shown instead. A placeholder
         * until the model has been timed on the phone.
         */
        const val REPLY_TIMEOUT_MS = 5_000L

        /** The first try, and one retry. */
        const val ATTEMPTS = 2

        /** After the timeout, how long a model gets to stop when asked before it counts as stuck. */
        const val STOP_GRACE_MS = 1_000L

        /** A model got stuck: until the app restarts, the pet says only her built-in lines. */
        @Volatile
        var modelStalled = false
            internal set

        private const val LAST_LINES = 10
        private const val RECENT_EVENTS = 3
    }
}
