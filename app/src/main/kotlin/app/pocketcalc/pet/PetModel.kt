package app.pocketcalc.pet

import android.content.Context
import java.io.File
import java.security.MessageDigest

/** llama.cpp, through src/main/cpp/pet_llm.cpp. Text crosses as UTF-8 bytes. */
internal object Llama {
    external fun init(libDir: String)
    external fun load(path: String, nCtx: Int, nThreads: Int, mode: Int): Long
    external fun generate(
        handle: Long, prefix: ByteArray, rest: ByteArray, grammar: ByteArray,
        seed: Int, temp: Float, topP: Float, topK: Int, minP: Float, maxTokens: Int,
    ): ByteArray?
    external fun stop(handle: Long, stop: Boolean)
    external fun free(handle: Long)
    external fun stats(handle: Long): LongArray
    external fun progress(handle: Long): LongArray
    external fun systemInfo(): String
}

/** How the model's file is read: llama.cpp's choice, memory-mapped from the file, or loaded fully into RAM. */
enum class ModelLoad(internal val code: Int) { AUTO(0), MAPPED(1), IN_RAM(2) }

/** What a reply in progress is doing: tells slow from stuck. No text. */
data class ModelProgress(val step: Step, val tokens: Int, val quietMs: Long) {
    enum class Step(val title: String) {
        IDLE("idle"), TOKENIZE("reading the prompt's words"), SYSTEM("reading the system prompt"),
        PROMPT("reading the event"), SAMPLE("choosing a token"), DECODE("taking in a token"),
    }
}

/** How the last reply went: tokens read (the prompt) and written (the reply), and the time each took. No text. */
data class ReplyStats(val promptTokens: Long, val promptMs: Double, val replyTokens: Long, val replyMs: Double, val cached: Boolean) {
    val promptPerSecond: Double get() = if (promptMs > 0) promptTokens * 1000 / promptMs else 0.0
    val replyPerSecond: Double get() = if (replyMs > 0) replyTokens * 1000 / replyMs else 0.0
}

/** The sampling settings from pet_prompt.json. repeat_penalty must stay 1.0 (off): the bridge has no penalty sampler. */
data class Sampling(val temperature: Float, val topP: Float, val topK: Int, val minP: Float, val maxTokens: Int, val contextSize: Int)

/**
 * The pet's model, loaded. Use it from one thread; only [cancel] may be called from another.
 * It never logs, and neither does llama.cpp: prompts and replies hold nicknames and the couple's words.
 *
 * Dropping an old reply for a newer event, without a race: the pet thread calls [resume] and only then checks
 * that its event is still the newest; a newer event marks itself newest and only then calls [cancel]. Whichever
 * order they run in, the stale reply is never generated, and a cancel is never lost to a reset.
 */
class PetModel private constructor(private var handle: Long, private val sampling: Sampling) : PetGenerator {
    private val lock = Any()

    /** The raw reply (JSON), or null if it failed or was cancelled. [prompt] is PetBrain.prompt()'s output. */
    override fun generate(prompt: String, grammar: String, seed: Int): String? {
        val split = prompt.indexOf(USER_TURN)
        require(split > 0) { "not a pet prompt" }
        // The system part is the same every time, so llama.cpp keeps it in its cache and reads only the event.
        val prefix = prompt.substring(0, split).toByteArray()
        val rest = prompt.substring(split).toByteArray()
        val h = synchronized(lock) { handle }.takeIf { it != 0L } ?: return null
        val out = Llama.generate(
            h, prefix, rest, grammar.toByteArray(), seed,
            sampling.temperature, sampling.topP, sampling.topK, sampling.minP, sampling.maxTokens,
        )
        rest.fill(0)
        return out?.let { bytes -> String(bytes, Charsets.UTF_8).also { bytes.fill(0) } }
    }

    /** Stops the reply in progress soon (it returns null), and any reply started before [resume]. */
    override fun cancel() = synchronized(lock) { if (handle != 0L) Llama.stop(handle, true) }

    /** Lets replies run again after [cancel]. Call on the generating thread, before checking the event is still current. */
    override fun resume() = synchronized(lock) { if (handle != 0L) Llama.stop(handle, false) }

    /** What the reply in progress is doing right now. Any thread. */
    fun progress(): ModelProgress? = synchronized(lock) {
        if (handle == 0L) return null
        val p = Llama.progress(handle)
        ModelProgress(ModelProgress.Step.entries.getOrElse(p[0].toInt()) { ModelProgress.Step.IDLE }, p[1].toInt(), p[2])
    }

    /** Timing of the last [generate]. Call on the generating thread. */
    fun lastStats(): ReplyStats? = synchronized(lock) {
        if (handle == 0L) return null
        val s = Llama.stats(handle)
        ReplyStats(s[0], s[1] / 1000.0, s[2], s[3] / 1000.0, s[4] == 1L)
    }

    /** Frees the model and its cache. Call from the thread that generates, never during [generate]. */
    fun close() = synchronized(lock) {
        if (handle != 0L) Llama.free(handle)
        handle = 0L
    }

    companion object {
        /**
         * Threads llama.cpp uses. Temporary: the Snapdragon 695 has 2 fast cores. Open item: time 2, 4 and 6 on the
         * phone (tools/pet_phone_tests.sh) and keep the fastest.
         */
        const val THREADS = 2

        private const val USER_TURN = "<|im_start|>user\n"
        private var ready: Boolean? = null

        /** Null if this device can't run it or the file won't load. Slow. */
        @Synchronized
        fun load(context: Context, file: File, sampling: Sampling, threads: Int = THREADS, mode: ModelLoad = ModelLoad.AUTO): PetModel? {
            if (ready == null) {
                ready = runCatching {
                    System.loadLibrary("petllm")
                    Llama.init(context.applicationInfo.nativeLibraryDir)
                }.isSuccess
            }
            if (ready != true) return null
            val handle = Llama.load(file.path, sampling.contextSize, threads, mode.code)
            return if (handle == 0L) null else PetModel(handle, sampling)
        }
    }
}

/**
 * The model file: too big for the APK, and llama.cpp needs a real file. It's pushed over adb into this app's
 * folder in shared storage (tools/push_pet_model.ps1), moved into private storage the first time it's needed,
 * and checked against [SHA256] before it's ever used.
 */
object PetModelFile {
    const val NAME = "pet-brain-q4_k_m.gguf"
    const val SHA256 = "3a99a8d53ee20257ec95363a1c066286d25a828ae5ebbb9a4167911970779269"

    /** The verified model, or null if it isn't on this phone. Reads all 400 MB the first time: call off the main thread. */
    @Synchronized
    fun ready(context: Context): File? {
        val dir = File(context.noBackupFilesDir, "pet").apply { mkdirs() }
        val file = File(dir, NAME)
        val checked = File(dir, "$NAME.ok")
        fun stamp() = "${file.length()}:${file.lastModified()}"

        if (file.exists()) {
            if (checked.exists() && checked.readText() == stamp()) return file
            if (file.inputStream().use { hash(it) { _, _ -> } } == SHA256) return file.also { checked.writeText(stamp()) }
            file.delete()
            checked.delete()
        }
        val pushed = context.getExternalFilesDir(null)?.let { File(it, NAME) }?.takeIf { it.isFile } ?: return null
        val part = File(dir, "$NAME.part")
        val sum = runCatching {
            pushed.inputStream().use { input -> part.outputStream().use { out -> hash(input) { b, n -> out.write(b, 0, n) } } }
        }.getOrElse {
            part.delete()  // most likely out of space: keep the pushed copy for another try
            return null
        }
        pushed.delete()
        if (sum != SHA256 || !part.renameTo(file)) {
            part.delete()
            return null
        }
        checked.writeText(stamp())
        return file
    }

    private inline fun hash(input: java.io.InputStream, each: (ByteArray, Int) -> Unit): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(1 shl 20)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
            each(buffer, n)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
