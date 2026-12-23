package app.pocketcalc.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.pocketcalc.chat.Attachment
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/** A photo ready to send: a fresh JPEG, so nothing from the original file (place, camera, time) goes with it. */
class PreparedPhoto(val jpeg: ByteArray, val width: Int, val height: Int)

object Photos {
    private const val MAX_EDGE = 1_280
    /** Small enough to travel in one encrypted envelope, even over a slow Tor circuit. */
    const val MAX_BYTES = 290_000

    /**
     * Reads the picked image, turns it the right way up, shrinks it to at most 1280 px and re-encodes
     * it as JPEG, stepping quality (then size) down until it fits. Returns null if it can't be read.
     */
    fun prepare(context: Context, uri: Uri): PreparedPhoto? = runCatching {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        // A bounds-only decode returns no bitmap by design; it just fills in the size.
        (resolver.openInputStream(uri) ?: return null).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_EDGE) sample *= 2
        val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) } ?: return null
        val rotation = resolver.openInputStream(uri)?.use {
            when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } ?: 0f
        var edge = MAX_EDGE
        while (edge >= 480) {
            val scaled = fit(decoded, edge, rotation)
            for (quality in intArrayOf(85, 75, 65, 55)) {
                val out = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
                if (out.size() <= MAX_BYTES) {
                    val photo = PreparedPhoto(out.toByteArray(), scaled.width, scaled.height)
                    if (scaled !== decoded) scaled.recycle()
                    decoded.recycle()
                    return photo
                }
            }
            if (scaled !== decoded) scaled.recycle()
            edge = (edge * 0.8f).toInt()
        }
        decoded.recycle()
        null
    }.getOrNull()

    private fun fit(source: Bitmap, edge: Int, rotation: Float): Bitmap {
        val scale = minOf(1f, edge.toFloat() / max(source.width, source.height))
        if (scale >= 1f && rotation == 0f) return source
        val matrix = Matrix().apply {
            postScale(scale, scale)
            postRotate(rotation)
        }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    /** Decodes a stored photo at about [targetEdge] px on its long side, for showing. */
    fun decode(jpeg: ByteArray, targetEdge: Int): ImageBitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= targetEdge) sample *= 2
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
    }.getOrNull()

    /** Display size for a photo bubble, keeping its shape within sensible bounds. */
    fun aspect(width: Int, height: Int): Float =
        if (width <= 0 || height <= 0) 1f else (width.toFloat() / height).coerceIn(0.5f, 2f).let { (it * 100).roundToInt() / 100f }
}

/**
 * Decrypted media held in memory while the app is open, so scrolling doesn't reload them. Emptied
 * whenever the app locks.
 */
object MediaCache {
    private val attachments = object : LruCache<String, Attachment>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Attachment) = value.data.size + 256
    }
    private val images = object : LruCache<String, ImageBitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }

    fun attachment(uid: String): Attachment? = attachments.get(uid)
    fun put(uid: String, attachment: Attachment) {
        attachments.put(uid, attachment)
    }

    fun image(key: String): ImageBitmap? = images.get(key)
    fun put(key: String, image: ImageBitmap) {
        images.put(key, image)
    }

    fun clear() {
        attachments.evictAll()
        images.evictAll()
        VoicePlayer.stop()
    }
}
