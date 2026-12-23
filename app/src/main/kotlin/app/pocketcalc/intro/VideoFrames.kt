package app.pocketcalc.intro

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import kotlin.math.max
import kotlin.math.roundToInt

/** Reads the start of a video the user picked into grayscale frames for [ClipBuilder]. */
object VideoFrames {
    const val MAX_SECONDS = 4
    // Sampled faster than the 10 fps playback, so clips play slightly slowed, like the prototype.
    private const val SAMPLE_FPS = 15
    // Longest side of each decoded frame: enough pixels per character even after cropping to the screen.
    private const val WORK_SIZE = 720

    /** Blocks while decoding; call off the main thread. Throws if the video can't be read. */
    fun extract(context: Context, uri: Uri, onProgress: (Float) -> Unit): List<GrayFrame> {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val count = max(1, (minOf(durationMs, MAX_SECONDS * 1000L) * SAMPLE_FPS / 1000).toInt())
            val frames = ArrayList<GrayFrame>(count)
            for (i in 0 until count) {
                val bitmap = frameAt(retriever, i * 1_000_000L / SAMPLE_FPS)
                if (bitmap != null) {
                    frames += toGray(bitmap)
                    bitmap.recycle()
                }
                onProgress((i + 1f) / count)
            }
            // A decoder can hand back an odd-sized frame; keep the ones matching the first.
            val first = frames.firstOrNull() ?: throw IllegalArgumentException("no readable frames")
            return frames.filter { it.width == first.width && it.height == first.height }
        } finally {
            retriever.release()
        }
    }

    private fun frameAt(retriever: MediaMetadataRetriever, timeUs: Long): Bitmap? {
        val option = MediaMetadataRetriever.OPTION_CLOSEST
        if (Build.VERSION.SDK_INT >= 27) return retriever.getScaledFrameAtTime(timeUs, option, WORK_SIZE, WORK_SIZE)
        val full = retriever.getFrameAtTime(timeUs, option) ?: return null
        val scale = WORK_SIZE.toFloat() / max(full.width, full.height)
        if (scale >= 1f) return full
        return Bitmap.createScaledBitmap(full, (full.width * scale).roundToInt(), (full.height * scale).roundToInt(), true)
            .also { full.recycle() }
    }

    private fun toGray(bitmap: Bitmap): GrayFrame {
        val width = bitmap.width
        val height = bitmap.height
        val argb = IntArray(width * height)
        bitmap.getPixels(argb, 0, width, 0, 0, width, height)
        // ITU-R BT.601 luma, as OpenCV's BGR2GRAY uses.
        return GrayFrame(width, height, ByteArray(argb.size) { i ->
            val p = argb[i]
            ((p shr 16 and 0xFF) * 299 + (p shr 8 and 0xFF) * 587 + (p and 0xFF) * 114 + 500).div(1000).toByte()
        })
    }
}
