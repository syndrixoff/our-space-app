package app.pocketcalc.mind

import android.content.Context
import android.os.Build
import app.pocketcalc.pet.Lfm
import app.pocketcalc.pet.LfmFile
import app.pocketcalc.pet.Pinned

/** One model Mochi can download: what it is [forWhat], and exactly which published version. */
class Piece(val file: Pinned, val forWhat: String, private val repo: String, private val commit: String, private val owner: String = "litert-community") {
    /** The version is part of the address, so a newer upload never gets in the way. */
    val url: String get() = "https://huggingface.co/$owner/$repo/resolve/$commit/${file.file}"
}

/** How much of what she needs is here: [have] of [total] bytes, [part] of them in a file that isn't whole yet. */
data class Got(val have: Long, val total: Long, val part: Long)

/** The models every phone gets, whatever its memory (owner's decision). Each is loaded only while there is room for it. The one she talks with comes first, so she can talk before the rest is here. */
object Kit {
    private val SMALL = Piece(Lfm.SMALL, "talking and seeing", "LFM2.5-VL-450M-tuned-LiteRT", "5bc21c1b2077e4442f0833f7f9ac5b6e4ab15375", "konradjr007")
    private val HEARING = Piece(Sense.HEARING, "writing down what's said", "parakeet-tdt-0.6b-v3", "d4eae169c98e8e74706426bf2f81c5402fdf2ae6")
    private val SEARCH = Piece(Sense.SEARCH_ALL, "remembering", "embeddinggemma-2-740m-litert-lm", "8e39b14c46793eb93dbcda2aa21c6c7bf9779689")

    private val VOICE = Piece(Sense.VOICE, "her voice", "phonon-31m-en", "ee374c33f0f6f8ed1d9f761e21cdb97df6accfe8")

    /** Everything, except what this version of Android can't run: the speech library needs Android 9. */
    fun pieces(sdk: Int): List<Piece> = listOf(SMALL, VOICE, HEARING, SEARCH).filter { it.file != Sense.HEARING && it.file != Sense.VOICE || sdk >= HearingService.MIN_SDK }

    fun pieces(): List<Piece> = pieces(Build.VERSION.SDK_INT)

    /** What this phone still lacks, in the order to fetch it. Any file that does the same job counts as here. */
    fun missing(context: Context): List<Piece> = pieces().filter { !LfmFile.any(context, it.file) }

    fun got(context: Context): Got {
        val pieces = pieces()
        val missing = missing(context)
        val part = missing.sumOf { LfmFile.part(context, it.file).length() }
        return Got(pieces.filter { it !in missing }.sumOf { it.file.size } + part, pieces.sumOf { it.file.size }, part)
    }
}
