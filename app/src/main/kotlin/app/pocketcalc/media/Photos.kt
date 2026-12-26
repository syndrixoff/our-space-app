package app.pocketcalc.media

import android.content.ContentUris
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.pocketcalc.chat.Attachment
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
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
    fun prepare(context: Context, uri: Uri): PreparedPhoto? {
        val resolver = context.contentResolver
        return prepare({ resolver.openInputStream(uri) }, turn = null)
    }

    /**
     * The same for a photo from the app's own camera: [jpeg] as the camera gave it (only ever in memory), turned
     * [rotation] degrees to stand upright. The camera's own notes in it are ignored, like everything else in it.
     */
    fun prepare(jpeg: ByteArray, rotation: Int): PreparedPhoto? = prepare({ ByteArrayInputStream(jpeg) }, turn = rotation.toFloat())

    /** [turn]: how far to turn it upright, or null to go by the file's own orientation tag. */
    private fun prepare(open: () -> InputStream?, turn: Float?): PreparedPhoto? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        // A bounds-only decode returns no bitmap by design; it just fills in the size.
        (open() ?: return null).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_EDGE) sample *= 2
        val decoded = open()?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) } ?: return null
        val rotation = turn ?: open()?.use {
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

    /** A name like the camera's for a saved copy, so it doesn't stand out among the others. */
    fun copyName(now: Long = System.currentTimeMillis()): String = "IMG_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(now)) + ".jpg"

    /**
     * Writes a copy of a stored photo where Android's "Save as" screen pointed, only ever when asked (after the secret
     * code). The copy is the JPEG as it was sent, so nothing from the original file (place, camera, time) is in it.
     * False if it couldn't be written.
     */
    fun writeCopy(context: Context, uri: Uri, jpeg: ByteArray): Boolean = runCatching {
        (context.contentResolver.openOutputStream(uri, "wt") ?: error("no stream")).use { it.write(jpeg) }
    }.isSuccess

    /**
     * Android 11 and up: the system's own "delete this photo?" prompt for a picked original, once it's safe in the app.
     * Null when Android won't offer one for it (older Android, a photo in the cloud, or not allowed): delete it in the
     * gallery then.
     */
    fun deleteRequest(context: Context, picked: Uri): IntentSender? {
        if (Build.VERSION.SDK_INT < 30) return null
        for (uri in listOfNotNull(picked, galleryUri(picked))) {
            runCatching { return MediaStore.createDeleteRequest(context.contentResolver, listOf(uri)).intentSender }
        }
        return null
    }

    /**
     * The photo picker's address for a photo kept on this phone ends in its id in the gallery
     * (content://media/picker/0/com.android.providers.media.photopicker/media/ID): the gallery's own address for it.
     */
    private fun galleryUri(picked: Uri): Uri? {
        val segments = picked.pathSegments
        if (picked.authority != MediaStore.AUTHORITY || segments.firstOrNull()?.startsWith("picker") != true) return null
        if (LOCAL_PICKER !in segments) return null
        val id = segments.lastOrNull()?.toLongOrNull() ?: return null
        return ContentUris.withAppendedId(MediaStore.Images.Media.getContentUri("external"), id)
    }

    private const val LOCAL_PICKER = "com.android.providers.media.photopicker"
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
