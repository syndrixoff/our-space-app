package app.pocketcalc.mind

import android.content.Context
import app.pocketcalc.pet.Hardware
import app.pocketcalc.pet.LfmFile
import app.pocketcalc.pet.LfmModel
import com.google.ai.edge.litertlm.EmbeddingEngine
import com.google.ai.edge.litertlm.EmbeddingEngineConfig
import com.google.ai.edge.litertlm.EmbeddingOptions
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.InputData
import com.google.ai.edge.litertlm.LogSeverity

/** Turns words, sound or a picture into a vector that says what it means (EmbeddingGemma 2). Loads when first asked; [close] lets it go. */
object Finder {
    private const val SIZE = 256
    private const val MOST_CHARS = 1_000
    private const val ASKING = "task: search result | query: "
    private var engine: EmbeddingEngine? = null
    /** Tests only: run it here and nowhere else. */
    @Volatile internal var only: app.pocketcalc.pet.On? = null
    /** The engine takes sound and pictures too. */
    private var all = false

    /** Where it runs, for tests: which file and hardware. */
    @Volatile internal var on = ""
        private set

    fun can(context: Context): Boolean = LfmFile.any(context, Sense.SEARCH_ALL) || LfmFile.any(context, Sense.SEARCH)

    /** For something to be found later. Null if the model isn't here or failed. */
    fun kept(context: Context, text: String): ByteArray? = vector(context, InputData.Text("title: none | text: ${text.take(MOST_CHARS)}"))

    /** A picture (a JPEG) to be found later. Null too if only the words version is here. */
    fun kept(context: Context, jpeg: ByteArray): ByteArray? = vector(context, InputData.Image(jpeg))

    /** For something being looked for. */
    fun asked(context: Context, text: String): ByteArray? = vector(context, InputData.Text(ASKING + text.take(MOST_CHARS)))

    /** The same for something said aloud (16 kHz mono), from its sound. Null too if only the words version is here. */
    fun asked(context: Context, sound: ShortArray): ByteArray? = vector(context, InputData.Text(ASKING), InputData.Audio(LfmModel.wav(sound)))

    /** The version that takes sound is on this phone. */
    fun hears(context: Context): Boolean = LfmFile.any(context, Sense.SEARCH_ALL)

    /** Loads it, so the first question doesn't wait for that. */
    @Synchronized
    fun wake(context: Context) {
        open(context)
    }

    @Synchronized
    private fun open(context: Context): EmbeddingEngine? = engine ?: listOf(Sense.SEARCH_ALL, Sense.SEARCH).firstNotNullOfOrNull { which ->
        Hardware.ways(context, which).filter { only == null || it.on == only }.firstNotNullOfOrNull { way ->
            runCatching {
                val file = LfmFile.ready(context, way.file) ?: return@runCatching null
                Engine.setNativeMinLogSeverity(LogSeverity.INFINITY)
                val backend = { LfmModel.backend(context, way.on.name) }
                val whole = which == Sense.SEARCH_ALL
                val made = EmbeddingEngine(EmbeddingEngineConfig(modelPath = file.path, backend = backend(), visionBackend = if (whole) backend() else null, audioBackend = if (whole) backend() else null, cacheDir = LfmFile.cache(context).path))
                Hardware.starting(context, way) { made.initialize() }
                all = whole
                on = "${way.file.file} on ${way.on}"
                made
            }.getOrNull()
        }
    }?.also { engine = it }

    @Synchronized
    private fun vector(context: Context, vararg parts: InputData): ByteArray? = runCatching {
        val engine = open(context) ?: return null
        if (!all && parts.any { it !is InputData.Text }) return null
        Memories.pack(engine.computeEmbedding(parts.toList(), EmbeddingOptions(normalize = true, insertSpecialTokens = true, outputSize = SIZE)).embedding)
    }.getOrNull()

    @Synchronized
    fun close() {
        engine?.close()
        engine = null
    }
}
