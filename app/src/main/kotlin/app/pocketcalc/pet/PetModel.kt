package app.pocketcalc.pet

import android.content.Context
import android.content.res.AssetManager
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** llama.cpp, through src/main/cpp/pet_llm.cpp. Text crosses as UTF-8 bytes. */
internal object Llama {
    external fun init(libDir: String)
    external fun load(path: String, nCtx: Int, nThreads: Int, nThreadsBatch: Int, mode: Int): Long
    external fun generate(
        handle: Long, prefix: ByteArray, rest: ByteArray, grammar: ByteArray,
        seed: Int, temp: Float, topP: Float, topK: Int, minP: Float, maxTokens: Int, partial: Partial?,
    ): ByteArray?

    /** The reply so far, after every token, on the generating thread. False ends the reply there. */
    fun interface Partial {
        fun onText(utf8: ByteArray): Boolean
    }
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
    override fun generate(prompt: String, grammar: String, seed: Int): String? = run(prompt, grammar, seed, null)

    override fun generateStreaming(prompt: String, grammar: String, seed: Int, soFar: (String) -> Boolean): String? =
        run(prompt, grammar, seed, soFar)

    private fun run(prompt: String, grammar: String, seed: Int, soFar: ((String) -> Boolean)?): String? {
        val split = prompt.indexOf(USER_TURN)
        require(split > 0) { "not a pet prompt" }
        // The system part is the same every time, so llama.cpp keeps it in its cache and reads only the event.
        val prefix = prompt.substring(0, split).toByteArray()
        val rest = prompt.substring(split).toByteArray()
        val h = synchronized(lock) { handle }.takeIf { it != 0L } ?: return null
        val partial = soFar?.let { f -> Llama.Partial { bytes -> f(PetText.complete(bytes)).also { bytes.fill(0) } } }
        val out = Llama.generate(
            h, prefix, rest, grammar.toByteArray(), seed,
            sampling.temperature, sampling.topP, sampling.topK, sampling.minP, sampling.maxTokens, partial,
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
         * Threads that write the reply: on the vivo V2422 (Snapdragon 695, 2 fast cores) 2 were fastest (22 tokens/s
         * with the 0.5B brain, 14 with 4): writing waits on memory, and slow cores only add waiting.
         */
        const val THREADS = 2

        /** [THREADS] on a phone with 2 fast cores, up to 4 on one with more (Cores): each phone at its own best. */
        val threads: Int by lazy { Cores.fast() }

        /** Threads that read the prompt: reading is plain arithmetic, so more cores help there. To time on the phone. */
        const val PROMPT_THREADS = 4

        private const val USER_TURN = "<|im_start|>user\n"
        private var ready: Boolean? = null

        /** Null if this device can't run it or the file won't load. Slow. */
        @Synchronized
        fun load(
            context: Context, file: File, sampling: Sampling, threads: Int = Companion.threads, mode: ModelLoad = ModelLoad.AUTO,
            promptThreads: Int = PROMPT_THREADS,
        ): PetModel? {
            if (ready == null) {
                ready = runCatching {
                    System.loadLibrary("petllm")
                    Llama.init(context.applicationInfo.nativeLibraryDir)
                }.isSuccess
            }
            if (ready != true) return null
            val handle = Llama.load(file.path, sampling.contextSize, threads, promptThreads, mode.code)
            return if (handle == 0L) null else PetModel(handle, sampling)
        }
    }
}

/**
 * The model file. llama.cpp needs a real file, so it's put into private storage the first time it's needed and
 * checked against [SHA256] before it's ever used. It comes from the complete setup APK, which has it inside
 * (-PwithBrain), or is pushed over adb into this app's folder in shared storage (tools/push_pet_model.ps1), or is
 * downloaded in the app from [URL] (BrainDownload). Once here it stays: a small update APK without it doesn't take it
 * away.
 */
object PetModelFile {
    const val NAME = "pet-brain-q4_k_m.gguf"
    /** Qwen2.5-1.5B-Instruct, tuned on Mochi's moments (tools/pet_training), Q4_K_M. */
    const val SHA256 = "4be29979bd694c28b2a13e3e4bdc421fa754f45d0adc1a388542adad6c15eb61"
    /** Its size in bytes (940 MB). */
    const val SIZE = 986_054_688L
    /**
     * Where the app downloads it, when neither the APK nor adb brought it: a GitHub release asset, fetched through Tor.
     * A new brain goes up under a new tag, with a new [SHA256] and [SIZE] here.
     */
    const val URL = "https://github.com/syndrixoff/our-space-app/releases/download/brain-1/$NAME"

    /** True while the in-app download writes [NAME].part: nothing else touches that file meanwhile. */
    @Volatile internal var downloading = false

    /** The verified model, or null if it isn't on this phone. Reads all 940 MB the first time: call off the main thread. */
    @Synchronized
    fun ready(context: Context): File? {
        val dir = dir(context)
        val file = File(dir, NAME)
        val checked = File(dir, "$NAME.ok")

        if (file.exists()) {
            if (checked.exists() && checked.readText() == stamp(file, SHA256)) return file
            if (file.inputStream().use { hash(it) { _, _ -> } } == SHA256) return file.also { checked.writeText(stamp(file, SHA256)) }
            file.delete()
            checked.delete()
        }
        // The download owns the .part until it's whole and checked; then the file above is there.
        if (downloading) return null
        val pushed = pushed(context)
        // Only with a whole copy at hand: otherwise the .part may be a download, to carry on with later.
        if (pushed == null && !hasBundled(context)) return null
        val part = part(context).apply { delete() }   // half unpacked or half downloaded: this copy is whole
        val sum = runCatching {
            (pushed?.inputStream() ?: bundled(context, dir) ?: return null).use { input -> part.outputStream().use { out -> hash(input) { b, n -> out.write(b, 0, n) } } }
        }.getOrElse {
            part.delete()  // most likely out of space: keep the pushed copy for another try
            return null
        }
        pushed?.delete()
        return if (keep(part, file, checked, sum, SHA256)) file else null
    }

    /**
     * The downloaded [NAME].part, checked against [SHA256] (reads all 940 MB) and kept as the brain. Null if it isn't
     * the brain: then it's deleted, damaged. Call off the main thread.
     */
    @Synchronized
    fun install(context: Context): File? {
        val dir = dir(context)
        val file = File(dir, NAME)
        return if (adopt(part(context), file, File(dir, "$NAME.ok"), SHA256)) file else null
    }

    /** Hashes [part] and makes it [file] if it's [expected]; deletes it if not (or if it can't be read). */
    internal fun adopt(part: File, file: File, checked: File, expected: String): Boolean =
        keep(part, file, checked, runCatching { part.inputStream().use { hash(it) { _, _ -> } } }.getOrNull(), expected)

    private fun keep(part: File, file: File, checked: File, sum: String?, expected: String): Boolean {
        if (sum != expected || !part.renameTo(file)) {
            part.delete()
            return false
        }
        checked.writeText(stamp(file, expected))
        return true
    }

    /** Which brain was checked, too: a new SHA256 means the old file is checked again (and goes). */
    private fun stamp(file: File, sha: String) = "$sha:${file.length()}:${file.lastModified()}"

    /** True if the brain is on this phone (checked when it's loaded, not here). */
    fun has(context: Context): Boolean = File(dir(context), NAME).isFile

    /** True if a whole copy will be unpacked the next time she's opened: the complete APK's, or one pushed over adb. */
    fun comesAnotherWay(context: Context): Boolean = pushed(context) != null || hasBundled(context)

    /** Where the brain is written before it's checked: unpacked, or as much as has been downloaded so far. */
    fun part(context: Context): File = File(dir(context), "$NAME.part")

    /** Her folder in this app's private storage, kept out of backups. */
    fun dir(context: Context): File = File(context.noBackupFilesDir, "pet").apply { mkdirs() }

    private fun pushed(context: Context): File? = context.getExternalFilesDir(null)?.let { File(it, NAME) }?.takeIf { it.isFile }

    private fun hasBundled(context: Context): Boolean = runCatching { context.assets.openFd(BUNDLED).close() }.isSuccess

    /** The one inside the setup APK, or null if this APK has none, or there's no room to unpack it. */
    private fun bundled(context: Context, dir: File): InputStream? {
        val size = runCatching { context.assets.openFd(BUNDLED).use { it.length } }.getOrNull() ?: return null
        return if (dir.usableSpace > size + SPARE_BYTES) context.assets.open(BUNDLED, AssetManager.ACCESS_STREAMING) else null
    }

    private const val BUNDLED = "pet-brain-1.5b-q4_k_m.gguf"
    /** Never fill the phone up for her sake. */
    internal const val SPARE_BYTES = 500L * 1024 * 1024

    private inline fun hash(input: InputStream, each: (ByteArray, Int) -> Unit): String {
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
