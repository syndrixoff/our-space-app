package app.pocketcalc.media

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.format.DateFormat
import android.util.Size
import androidx.activity.ComponentActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import app.pocketcalc.chat.Attachment
import app.pocketcalc.crypto.DeviceKey
import app.pocketcalc.data.PeekWatch
import app.pocketcalc.data.Session
import java.io.File
import java.nio.ByteBuffer
import java.util.Date
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Someone is trying to get into the app (PeekWatch): one photo from the front camera, sent to your partner in the chat
 * with a warning. Off until turned on in Settings, which asks for the camera.
 *
 * The photo is sealed with this phone's key as soon as it's taken and waits like that until it's sent: at once while
 * the vault is open in memory, otherwise at the next unlock (without the vault's key nothing can be sent). Never a
 * plain file, never in the gallery. Android shows its own green camera dot meanwhile; no app can hide that.
 */
object PeekAlert {
    private const val PREFS = "settings"
    private const val ON = "pk"
    private const val AAD = "pc-peek-v1"
    /** Waiting alerts kept at most: the first ones are the ones worth having. */
    private const val MAX_WAITING = 5
    /** The ending of one whose words were sent and whose photo wasn't yet. */
    private const val TOLD = "told"
    private const val CAMERA_WAIT_MS = 8_000L

    private val watch = PeekWatch()
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "peek").apply { isDaemon = true } }
    private val key by lazy { DeviceKey("settings-peek") }

    fun cameraAllowed(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    fun isOn(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ON, false) && cameraAllowed(context)

    fun set(context: Context, on: Boolean) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(ON, on).apply()

    /** A code or passphrase was tried. Main thread. */
    fun tried(activity: ComponentActivity, right: Boolean) {
        // Counted on the phone's uptime: changing the clock doesn't fool it.
        // Tries while it's off don't count: they'd start the pause between photos, and it would stay silent once on.
        if (!isOn(activity) || !watch.record(right, SystemClock.elapsedRealtime())) return
        val now = System.currentTimeMillis()
        val app = activity.applicationContext
        takePhoto(activity) { photo ->
            worker.execute {
                runCatching { keep(app, now, photo) }
                sendWaiting(app)
            }
        }
    }

    /** Sends what's waiting, if the vault is open: after an unlock. */
    fun flush(context: Context) {
        val app = context.applicationContext
        worker.execute { sendWaiting(app) }
    }

    /** One quiet photo, no preview. [answer] gets null if the camera can't: the warning still goes without it. */
    private fun takePhoto(activity: ComponentActivity, answer: (PreparedPhoto?) -> Unit) {
        val main = ContextCompat.getMainExecutor(activity)
        val answered = AtomicBoolean(false)
        fun done(photo: PreparedPhoto?) {
            if (answered.compareAndSet(false, true)) answer(photo)
        }
        // A camera that never answers (held by another app, a driver hanging) mustn't swallow the warning.
        Handler(Looper.getMainLooper()).postDelayed({ done(null) }, CAMERA_WAIT_MS)
        val future = ProcessCameraProvider.getInstance(activity)
        future.addListener({
            val capture = ImageCapture.Builder()
                .setFlashMode(ImageCapture.FLASH_MODE_OFF)
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setResolutionStrategy(ResolutionStrategy(Size(1600, 1200), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                        .build(),
                )
                .build()
            runCatching {
                val provider = future.get()
                provider.bindToLifecycle(activity, CameraSelector.DEFAULT_FRONT_CAMERA, capture)
                capture.takePicture(main, object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        val rotation = image.imageInfo.rotationDegrees
                        val jpeg = image.use { val b = it.planes[0].buffer; ByteArray(b.remaining()).also(b::get) }
                        provider.unbind(capture)
                        worker.execute { done(Photos.prepare(jpeg, rotation).also { jpeg.fill(0) }) }
                    }

                    override fun onError(error: ImageCaptureException) {
                        provider.unbind(capture)
                        done(null)
                    }
                })
            }.onFailure { done(null) }
        }, main)
    }

    private fun folder(context: Context) = File(context.noBackupFilesDir, "pk").apply { mkdirs() }

    private fun keep(context: Context, at: Long, photo: PreparedPhoto?) {
        val dir = folder(context)
        // Left half-written by a crash.
        dir.listFiles { f -> f.extension == "part" }?.forEach { it.delete() }
        if (dir.list().orEmpty().size >= MAX_WAITING) return
        val jpeg = photo?.jpeg ?: ByteArray(0)
        val plain = ByteBuffer.allocate(16 + jpeg.size).putLong(at).putInt(photo?.width ?: 0).putInt(photo?.height ?: 0).put(jpeg).array()
        val part = File(dir, "$at.part")
        part.writeBytes(key.seal(plain, AAD))
        part.renameTo(File(dir, "$at.pk"))
        plain.fill(0)
    }

    /** Each is kept until it's safely in the chat's own queue, so a lock in the middle loses nothing. */
    private fun sendWaiting(context: Context) {
        for (file in folder(context).listFiles { f -> f.extension == "pk" || f.extension == TOLD }.orEmpty().sortedBy { it.name }) {
            if (!Session.isUnlocked) return
            val plain = runCatching { ByteBuffer.wrap(key.open(file.readBytes(), AAD)) }.getOrNull()
            if (plain == null) {
                file.delete()
                continue
            }
            val at = plain.long
            val width = plain.int
            val height = plain.int
            val jpeg = ByteArray(plain.remaining()).also(plain::get)
            runCatching {
                val chat = Session.messenger(context)
                val time = DateFormat.getTimeFormat(context).format(Date(at))
                val photo = if (jpeg.isEmpty()) "The camera couldn't take a photo." else "This is who was holding it:"
                var waiting = file
                if (file.extension != TOLD) {
                    chat.send("⚠️ THREAT: someone tried to get into our space on my phone at $time, with ${PeekWatch.LIMIT} wrong tries. $photo")
                    // The words are on their way: if the photo fails now, only the photo is tried again.
                    waiting = File(file.parentFile, "${file.nameWithoutExtension}.$TOLD").also { file.renameTo(it) }
                }
                if (jpeg.isNotEmpty()) chat.sendMedia(Attachment("photo", jpeg, width = width, height = height))
                waiting.delete()
            }.onFailure { return }
        }
    }
}
