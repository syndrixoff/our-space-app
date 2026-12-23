package app.pocketcalc.ui

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.TextureView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.viewinterop.AndroidView
import app.pocketcalc.pet.Bunny
import app.pocketcalc.pet.BunnyPose
import app.pocketcalc.pet3d.BunnyRenderer
import app.pocketcalc.pet3d.Glb
import app.pocketcalc.pet3d.GlbModel
import app.pocketcalc.pet3d.Pose3D
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The 3D bunny's model, read once from the app's assets (it was made in Blender: tools/bunny3d). */
internal object Pet3DModel {
    @Volatile private var loaded: GlbModel? = null

    fun get(context: Context): GlbModel? = loaded ?: synchronized(this) {
        loaded ?: runCatching { context.assets.open("pet/bunny3d.glb").use { Glb.parse(it.readBytes()) } }
            .onFailure { Log.w("Pet3D", "no 3D model", it) }.getOrNull()?.also { loaded = it }
    }

    /** OpenGL ES 3 is needed; nearly every phone has it, and without it she's drawn in 2D as before. */
    fun supported(context: Context): Boolean =
        (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.deviceConfigurationInfo?.reqGlEsVersion?.let { it >= 0x30000 } == true
}

/**
 * What the screen tells the 3D bunny each frame: her pose, where her feet are and how tall she is (px, as for the 2D
 * rig). [ready] turns true once she has been drawn, so the screen can stop drawing her in 2D; [failed] if 3D couldn't
 * start, so it keeps drawing her in 2D.
 */
@Stable
class Pet3DState {
    var ready by mutableStateOf(false)
        internal set
    var failed by mutableStateOf(false)
        internal set
    internal var view: Pet3DView? = null
    /** An extra turn of her whole body, degrees, on top of her pose (to look her over from every side). */
    var turn = 0f

    /** Hands over a frame: [bunny]'s 2D art draws her face onto the 3D head. */
    fun submit(pose: BunnyPose, bunny: Bunny?, ground: Offset, height: Float) {
        view?.submit(pose, bunny, ground, height, turn)
    }
}

/** The 3D bunny, drawn over whatever is behind it (transparent round her). Fill the same area the 2D rig drew in. */
@Composable
fun Pet3D(state: Pet3DState, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val model by produceState<GlbModel?>(null) {
        value = if (Pet3DModel.supported(context)) withContext(Dispatchers.Default) { Pet3DModel.get(context) } else null
        if (value == null) state.failed = true
    }
    val ready = model ?: return
    AndroidView(
        factory = { Pet3DView(it, ready, onReady = { state.ready = true }, onFailed = { state.failed = true }).also { view -> state.view = view } },
        modifier = modifier,
        onRelease = { view ->
            if (state.view === view) state.view = null
            state.ready = false
            view.release()
        },
    )
}

/**
 * A transparent TextureView with its own GL thread. The UI thread hands each frame's pose over ([submit]); the GL
 * thread draws the newest one it has (frames it can't keep up with are skipped, never queued). Her face is drawn on
 * the UI thread from the 2D art only when it changes, and handed over the same way.
 */
internal class Pet3DView(context: Context, private val model: GlbModel, private val onReady: () -> Unit, private val onFailed: () -> Unit) :
    TextureView(context), TextureView.SurfaceTextureListener {
    private val thread = HandlerThread("pet3d").apply { start() }
    private val handler = Handler(thread.looper)
    private val lock = Any()
    private val pending = Pose3D()
    private val drawing = Pose3D()
    private var pendingGround = Offset.Zero
    private var pendingHeight = 0f
    private var posted = false

    // Her face: drawn here from the 2D art, uploaded on the GL thread.
    private val faceBitmap = Bitmap.createBitmap(FACE_W, FACE_H, Bitmap.Config.ARGB_8888)
    private val faceCanvas = androidx.compose.ui.graphics.Canvas(faceBitmap.asImageBitmap())
    private val faceScope = CanvasDrawScope()
    private var faceKey = Long.MIN_VALUE
    private var faceDirty = false
    private val faceLock = Any()

    // GL thread only.
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var surface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var renderer: BunnyRenderer? = null
    private var texture: SurfaceTexture? = null
    private var width = 0
    private var height = 0
    private var shown = false
    private val ink = 2.2f * context.resources.displayMetrics.density

    init {
        isOpaque = false
        surfaceTextureListener = this
    }

    fun submit(pose: BunnyPose, bunny: Bunny?, ground: Offset, height: Float, turn: Float = 0f) {
        if (bunny != null) {
            val key = bunny.faceKey(pose)
            if (key != faceKey) {
                faceKey = key
                synchronized(faceLock) {
                    faceBitmap.eraseColor(0)
                    faceScope.draw(Density(1f), LayoutDirection.Ltr, faceCanvas, Size(FACE_W.toFloat(), FACE_H.toFloat())) {
                        scale(FACE_W / FACE_ART_W, FACE_H / FACE_ART_H, Offset.Zero) {
                            translate(-FACE_ART_X, -FACE_ART_Y) { bunny.drawFace(this, pose) }
                        }
                    }
                    faceDirty = true
                }
            }
        }
        synchronized(lock) {
            pending.copy(pose)
            pending.turn = turn
            pendingGround = ground
            pendingHeight = height
            if (posted) return
            posted = true
        }
        handler.post(::render)
    }

    fun release() {
        surfaceTextureListener = null
        handler.post {
            teardown()
            texture?.release()
            texture = null
        }
        thread.quitSafely()
    }

    override fun onSurfaceTextureAvailable(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
        handler.post {
            texture = surfaceTexture
            this.width = width
            this.height = height
            if (!setUp(surfaceTexture)) {
                teardown()
                post { onFailed() }
            } else {
                render()
            }
        }
    }

    override fun onSurfaceTextureSizeChanged(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
        handler.post {
            this.width = width
            this.height = height
            render()
        }
    }

    // We release the texture ourselves, on the GL thread, once it's no longer drawn to.
    override fun onSurfaceTextureDestroyed(surfaceTexture: SurfaceTexture): Boolean {
        handler.post {
            teardown()
            surfaceTexture.release()
            if (texture === surfaceTexture) texture = null
        }
        return false
    }

    override fun onSurfaceTextureUpdated(surfaceTexture: SurfaceTexture) = Unit

    private fun setUp(target: SurfaceTexture): Boolean = runCatching {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize" }
        val config = chooseConfig(samples = 4) ?: chooseConfig(samples = 0) ?: error("no EGL config")
        eglContext = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        check(eglContext != EGL14.EGL_NO_CONTEXT) { "eglCreateContext" }
        surface = EGL14.eglCreateWindowSurface(display, config, target, intArrayOf(EGL14.EGL_NONE), 0)
        check(surface != EGL14.EGL_NO_SURFACE) { "eglCreateWindowSurface" }
        check(EGL14.eglMakeCurrent(display, surface, surface, eglContext)) { "eglMakeCurrent" }
        renderer = BunnyRenderer(model).also { it.init() }
        true
    }.getOrElse {
        Log.w("Pet3D", "3D unavailable", it)
        false
    }

    private fun chooseConfig(samples: Int): EGLConfig? {
        val attributes = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_DEPTH_SIZE, 16, EGL14.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
            EGL14.EGL_SAMPLE_BUFFERS, if (samples > 0) 1 else 0, EGL14.EGL_SAMPLES, samples,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        return if (EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) && count[0] > 0) configs[0] else null
    }

    private fun render() {
        synchronized(lock) {
            drawing.copy(pending)
            posted = false
        }
        val r = renderer ?: return
        if (surface == EGL14.EGL_NO_SURFACE) return
        synchronized(faceLock) {
            if (faceDirty) {
                r.face(faceBitmap)
                faceDirty = false
            }
        }
        val ground = pendingGround
        r.draw(width, height, ground.x, ground.y, pendingHeight, ink, drawing)
        EGL14.eglSwapBuffers(display, surface)
        if (!shown && pendingHeight > 0f) {
            shown = true
            post { onReady() }
        }
    }

    private fun teardown() {
        if (display == EGL14.EGL_NO_DISPLAY) return
        if (eglContext != EGL14.EGL_NO_CONTEXT && surface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(display, surface, surface, eglContext)
            runCatching { renderer?.release() }
        }
        renderer = null
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
        if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, eglContext)
        EGL14.eglTerminate(display)
        surface = EGL14.EGL_NO_SURFACE
        eglContext = EGL14.EGL_NO_CONTEXT
        display = EGL14.EGL_NO_DISPLAY
    }

    private companion object {
        const val EGL_OPENGL_ES3_BIT = 0x40
        // The art's face area (as tools/bunny3d/make_bunny.py maps it onto the head) and the texture it's drawn into.
        const val FACE_ART_X = 150f
        const val FACE_ART_Y = 300f
        const val FACE_ART_W = 500f
        const val FACE_ART_H = 320f
        const val FACE_W = 640
        const val FACE_H = 410
    }
}
