package app.pocketcalc.pet

import android.content.Context
import app.pocketcalc.BuildConfig
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.BenchmarkInfo
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.LogSeverity
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch

/** A model that can be loaded as Mochi's brain, and let go again. */
interface Brain : PetGenerator {
    /** Call from the thread that generates, or when nothing generates. */
    fun close()
}

/** A model file the app knows, and uses only if it is exactly this one. */
interface Pinned {
    val file: String
    val sha256: String
    val size: Long
    /** Files of the same model made for certain hardware. */
    val made: List<Made> get() = emptyList()
}

/** The LFM models she can think with. Every phone uses SMALL (owner's decision). The others are for trying out: they run only where someone put them and SMALL isn't. */
enum class Lfm(override val file: String, override val sha256: String, override val size: Long, private val phoneGb: Int, private val freeMb: Int, override val made: List<Made>) : Pinned {
    /** For bigger phones. It hears what is said to it; its own voice isn't used yet. */
    OMNI("LFM3-Omni-2B_int8.litertlm", "2bb3ecc360523afc420895f1d5fd1b490dbe93608add532bae9e004b880f6c56", 3_226_812_416, 10, 3_600, listOf(
        Made("LFM3-Omni-2B_Google_Tensor_G6.litertlm", "6640b928d6ec2917ae5e78a70f5cd7f2640e60d543e62fbb21d1f634bfc7c5d7", 1_512_539_024, "Tensor_G6"),
        Made("LFM3-Omni-2B_int8_gpu.litertlm", "ae42ea189a16962329a0d1573421f4f66fcd11d0ad71af8c8b111e752dacfa26", 3_239_165_952, null),
    )),
    /** LFM3-VL-2B, tuned to talk as Mochi. It sees, but doesn't hear. An "8 GB" phone reports about 7.4. */
    BIG("LFM3-VL-2B_int4_gpu_composite_v0210_tuned.litertlm", "2aa6680756539eb8b00253281c9b8ad5bb652c72c97a5250598c4d48f8d439f5", 2_083_880_960, 7, 2_600, emptyList()),
    /** LFM2.5-VL-450M, tuned to talk as Mochi. There is no NPU file of the tuned one: the published one for Google's chips is untuned. */
    SMALL("LFM2.5-VL-450M_int4_fixB_v0200_tuned.litertlm", "e47317d0d73fd5acf0783b53be11022459af817cb6e21a5e9e35b4d7ae9bee13", 416_989_184, 0, 900, emptyList());

    /** A phone with this much memory in all could hold it. A "12 GB" phone reports about 11, hence the margin in [phoneGb]. Provisional until more phones are measured. 0: any phone may try, if enough is free. */
    fun holds(totalRam: Long): Boolean = totalRam >= phoneGb * 1_000_000_000L

    fun fits(totalRam: Long, freeRam: Long): Boolean = holds(totalRam) && freeRam >= freeMb * 1_000_000L
}

/**
 * An LFM model running in LiteRT-LM. Every reply is a fresh conversation, so nothing said before is kept inside it.
 * It never logs: prompts and replies hold nicknames.
 */
class LfmModel private constructor(private val engine: Engine, val which: Lfm, val backend: String, private val noThinking: Boolean) : Brain {
    private val lock = Any()
    /** One reply at a time: a second one waits for the first. */
    private val turn = Any()
    private var running: Conversation? = null
    @Volatile private var stopped = false

    /** The last reply's times in ms: until its first word, and until its end. */
    @Volatile var lastFirstMs = 0L
        private set
    @Volatile var lastTotalMs = 0L
        private set

    /** Why the last conversation couldn't start, in debug builds, so a test can say so. */
    @Volatile internal var lastFailure: Throwable? = null
        private set

    /** LiteRT-LM's own count of the last reply, in debug builds that switched its measuring on (LfmTalkDeviceTest). */
    @Volatile internal var lastCount: BenchmarkInfo? = null
        private set

    override fun generate(prompt: String, grammar: String, seed: Int): String? = generateStreaming(prompt, grammar, seed) { true }

    override fun generateStreaming(prompt: String, grammar: String, seed: Int, soFar: (String) -> Boolean): String? {
        val event = LfmPrompt.event(prompt) ?: return null
        val shape = LfmPrompt.Shape(grammar, seed, event.getJSONObject("pet").getString("name"))
        return run(LfmPrompt.system(event), LfmPrompt.examples(event, seed), Contents.of(LfmPrompt.user(event)), seed, MAX_TOKENS, shape::wrap, soFar)
    }

    /** It can answer a recording without anything written down first. */
    val hears: Boolean get() = which == Lfm.OMNI

    /**
     * Her answer to someone talking to her, streamed to [soFar] as plain words; null if it failed or was stopped.
     * [sound] (16 kHz mono, only if she [hears]) is what they said, instead of [said].
     */
    fun talk(system: String, before: List<Said>, said: String, name: String, seed: Int, sound: ShortArray? = null, soFar: (String) -> Boolean = { true }): String? =
        run(system, before.map { it.person to it.mochi }, if (sound == null) Contents.of(said) else Contents.of(Content.AudioBytes(wav(sound))), seed, TALK_TOKENS, { raw, done -> LfmTalk.tidy(raw, done, name) }) { MARK !in it && soFar(it) }?.takeIf { it.isNotBlank() }

    /**
     * One word thrown away, after a prompt as long as a real one. The GPU finishes setting itself up only when it is first
     * used (8 to 12 s for Omni on an S25), and nobody should wait for that. Part of loading.
     */
    fun warm() {
        val words = if (hears) Contents.of(Content.AudioBytes(wav(ShortArray(RATE) { (it % 7 - 3).toShort() }))) else Contents.of("hi")
        run("You are a small pet. " + "Someone said something kind to you today. ".repeat(WARM_LINES), emptyList(), words, 1, 1, { raw, _ -> raw to true }, { true })
    }

    /** What a picture (a JPEG) shows, in a sentence; null if she can't see it. */
    fun see(jpeg: ByteArray): String? =
        run(null, emptyList(), Contents.of(Content.ImageBytes(jpeg), Content.Text(LOOK)), 1, SEE_TOKENS, { raw, done -> LfmTalk.seen(raw, done) }, { true })?.takeIf { it.isNotBlank() }

    private fun run(
        system: String?, before: List<Pair<String, String>>, now: Contents, seed: Int, tokens: Int,
        shape: (raw: String, done: Boolean) -> Pair<String, Boolean>, soFar: (String) -> Boolean,
    ): String? = synchronized(turn) {
        val began = System.nanoTime()
        lastFirstMs = 0
        val config = ConversationConfig(
            systemInstruction = system?.let { Contents.of(it) },
            initialMessages = before.flatMap { (person, mochi) -> listOf(Message.user(person), Message.model(mochi)) },
            samplerConfig = SamplerConfig(topK = 40, topP = 0.9, temperature = 0.7, seed = seed and Int.MAX_VALUE),
            maxOutputToken = tokens,
        ).let { if (noThinking) it.copy(thinkingConfig = ThinkingConfig(false)) else it }
        (runCatching { engine.createConversation(config) }.onFailure { if (BuildConfig.DEBUG) lastFailure = it }.getOrNull() ?: return null).use { talk ->
            synchronized(lock) {
                if (stopped) return@synchronized null
                running = talk
            }
            try {
                val over = CountDownLatch(1)
                val raw = StringBuilder()
                var reply: String? = null
                var ended = false
                // The callbacks come one at a time, on the engine's thread; the latch hands their result over.
                talk.sendMessageStream(now, object : MessageCallback {
                    override fun onMessage(message: Message) {
                        if (ended) return
                        val piece = message.toString()
                        if (piece.isEmpty()) return
                        if (lastFirstMs == 0L) lastFirstMs = (System.nanoTime() - began) / 1_000_000
                        raw.append(piece)
                        take(false)
                    }

                    override fun onDone() {
                        if (!ended && !stopped) take(true)
                        over.countDown()
                    }

                    override fun onError(throwable: Throwable) = over.countDown()

                    private fun take(done: Boolean) {
                        val (text, whole) = shape(raw.toString(), done)
                        val go = soFar(text)
                        if (go && !whole) return
                        ended = true
                        if (go) reply = text
                        if (!done) talk.cancelProcess()
                    }
                })
                over.await()
                raw.setLength(0)
                @OptIn(ExperimentalApi::class)
                if (BuildConfig.DEBUG && ExperimentalFlags.enableBenchmark) lastCount = runCatching { talk.getBenchmarkInfo() }.getOrNull()
                lastTotalMs = (System.nanoTime() - began) / 1_000_000
                if (stopped) null else reply
            } finally {
                synchronized(lock) { running = null }
            }
        }
    }

    override fun cancel() = synchronized(lock) {
        stopped = true
        running?.cancelProcess()
        Unit
    }

    override fun resume() {
        stopped = false
    }

    override fun close() = engine.close()

    companion object {
        /** Why the last model couldn't load, in debug builds, so a test can say so. */
        @Volatile internal var loadFailure: Throwable? = null
            private set

        /** [pcm] (16 kHz mono) as a WAV file, which is how the model takes sound. */
        internal fun wav(pcm: ShortArray): ByteArray = ByteBuffer.allocate(44 + pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()).putInt(36 + pcm.size * 2).put("WAVEfmt ".toByteArray()).putInt(16)
            putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16)
            put("data".toByteArray()).putInt(pcm.size * 2)
            pcm.forEach { putShort(it) }
        }.array()

        private const val RATE = 16_000
        private const val WARM_LINES = 110
        /** Starts the model's own codes. In an answer they mean it is repeating or voicing the sound, not answering. */
        private const val MARK = "<|"
        private const val MAX_TOKENS = 48
        private const val TALK_TOKENS = 80
        private const val SEE_TOKENS = 60
        private const val LOOK = "Describe this photo in one short sentence: who or what is in it, and what is happening. " +
            "Never name a person or guess who they are: say a man, a woman, a child or people."
        /** Room for the latest messages (LfmTalk) and a few turns with her. Less room is less memory. */
        private const val CONTEXT = 2048

        /** Where [name] (an [On]) runs. */
        internal fun backend(context: Context, name: String): Backend = when (name) {
            "NPU" -> Backend.NPU(Hardware.libraries(context))
            "GPU" -> Backend.GPU()
            else -> Backend.CPU()
        }

        /**
         * Loaded on the first of [backends] that can; null if none can. Slow: seconds.
         * [noThinking] is for models that reason before they answer, as BIG does unless told not to.
         */
        fun load(context: Context, file: File, which: Lfm, backends: List<String> = listOf("GPU", "CPU"), noThinking: Boolean = which == Lfm.BIG, sees: Boolean = true): LfmModel? {
            Engine.setNativeMinLogSeverity(LogSeverity.INFINITY)
            for (name in backends) {
                val engine = Engine(
                    EngineConfig(
                        modelPath = file.path,
                        backend = backend(context, name),
                        // The small model's picture part has a step phone GPUs can't do.
                        visionBackend = if (!sees) null else if (name == "NPU" || which != Lfm.SMALL) backend(context, name) else Backend.CPU(),
                        // Measured on the processor only.
                        audioBackend = if (which != Lfm.OMNI) null else if (name == "NPU") backend(context, name) else Backend.CPU(),
                        maxNumTokens = CONTEXT,
                        cacheDir = LfmFile.cache(context).path,
                    ),
                )
                if (runCatching { engine.initialize() }.onFailure { if (BuildConfig.DEBUG) loadFailure = it }.isSuccess) return LfmModel(engine, which, name, noThinking)
                runCatching { engine.close() }
            }
            return null
        }
    }
}

/**
 * The model files. For now they only come over adb, into this app's folder in shared storage; they're copied into private
 * storage and used only if they are exactly the files pinned in [Lfm] and app.pocketcalc.mind.Sense.
 */
object LfmFile {
    fun has(context: Context): Boolean = Lfm.entries.any { any(context, it) }

    /** Some file of [which] that can run on this phone. */
    fun any(context: Context, which: Pinned): Boolean = Hardware.ways(context, which).isNotEmpty()

    fun has(context: Context, which: Pinned): Boolean = stored(context, which).isFile || pushed(context, which) != null

    /** The checked file, or null if it isn't here. Reads all of it the first time: call off the main thread. */
    @Synchronized
    fun ready(context: Context, which: Pinned): File? {
        val file = stored(context, which)
        val checked = File(file.path + ".ok")
        if (file.isFile && checked.isFile && checked.readText() == stamp(file, which)) return file
        val pushed = pushed(context, which)
        if (!file.isFile && pushed == null) return null
        if (pushed != null) {
            if (file.parentFile!!.usableSpace < pushed.length() + PetModelFile.SPARE_BYTES) return null
            val part = File(file.path + ".part")
            val whole = runCatching { copy(pushed, part) }.getOrNull() == which.sha256 && part.renameTo(file)
            pushed.delete()
            if (!whole) {
                part.delete()
                return null
            }
        } else if (runCatching { copy(file, null) }.getOrNull() != which.sha256) {
            file.delete()
            return null
        }
        checked.writeText(stamp(file, which))
        return file
    }

    /** What the engine works out about the model for this phone, so the next load is quicker. Nothing anyone said. */
    fun cache(context: Context): File = File(PetModelFile.dir(context), "cache").apply { mkdirs() }

    /** As much of it as has been downloaded so far (BrainDownload). */
    fun part(context: Context, which: Pinned) = File(PetModelFile.dir(context), which.file + ".down")

    /** The whole download, checked and kept. False if it isn't the right file: then it is deleted. Reads all of it. */
    @Synchronized
    fun install(context: Context, which: Pinned): Boolean =
        stored(context, which).let { PetModelFile.adopt(part(context, which), it, File(it.path + ".ok"), which.sha256) }

    private fun stored(context: Context, which: Pinned) = File(PetModelFile.dir(context), which.file)

    private fun pushed(context: Context, which: Pinned): File? =
        context.getExternalFilesDir(null)?.let { File(it, which.file) }?.takeIf { it.length() == which.size && it.canRead() }

    private fun stamp(file: File, which: Pinned) = "${which.sha256}:${file.length()}:${file.lastModified()}"

    /** The SHA-256 of [from], copied into [to] on the way when given. */
    private fun copy(from: File, to: File?): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(1 shl 20)
        from.inputStream().use { input ->
            val out = to?.outputStream()
            try {
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                    out?.write(buffer, 0, n)
                }
            } finally {
                out?.close()
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
