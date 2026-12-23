package app.pocketcalc.ui

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.Surface
import android.view.TextureView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.pocketcalc.pet3d.MochiStage
import com.google.android.filament.android.DisplayHelper
import com.google.android.filament.android.UiHelper
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * How the 3D view is doing, for Bunny lab: written by the view every frame on the main thread; read it there now
 * and then. Load times are ms from the view starting; -1 until reached.
 */
class Mochi3DStats {
    /** Reading mochi.glb from the app's assets (before the view starts). */
    var readMs = -1L
    /** Filament up and the file parsed. */
    var setupMs = -1L
    /** Her textures decoded and she's in the scene. */
    var texturesMs = -1L
    /** Her first frame done, shaders compiled included. */
    var firstFrameMs = -1L

    /** Frames drawn in the last full second. */
    var fpsNow = 0
        private set
    var drawn = 0
        private set
    /** Frames Filament skipped because the GPU was behind. */
    var skipped = 0
        private set
    /** Gaps between drawn frames longer than 34 ms: slower than 30 fps. */
    var slow = 0
        private set
    var worstGapMs = 0f
        private set
    private var cpuNanos = 0L
    private var gpuMs = 0.0
    private var gpuCount = 0
    private var started = 0L
    private var last = 0L
    private var second = 0L
    private var inSecond = 0
    /** Lowest and highest whole-second fps since [reset]. */
    var lowestFps = Int.MAX_VALUE
        private set
    var highestFps = 0
        private set

    val seconds: Float get() = if (started == 0L || last <= started) 0f else (last - started) / 1e9f
    val averageFps: Float get() = if (seconds > 0f) (drawn - 1).coerceAtLeast(0) / seconds else 0f
    val cpuMsPerFrame: Float get() = if (drawn > 0) cpuNanos / 1e6f / drawn else 0f
    /** -1 if the phone doesn't report GPU time. */
    val gpuMsPerFrame: Float get() = if (gpuCount > 0) (gpuMs / gpuCount).toFloat() else -1f

    /** Starts a fresh measurement (load times are kept). */
    fun reset() {
        drawn = 0; skipped = 0; slow = 0; worstGapMs = 0f; cpuNanos = 0L; gpuMs = 0.0; gpuCount = 0
        started = 0L; last = 0L; second = 0L; inSecond = 0; lowestFps = Int.MAX_VALUE; highestFps = 0
    }

    internal fun frame(nanos: Long, wasDrawn: Boolean, cpu: Long) {
        if (!wasDrawn) {
            skipped++
            return
        }
        if (started == 0L) {
            started = nanos
            second = nanos
        } else {
            val gap = (nanos - last) / 1e6f
            if (gap > worstGapMs) worstGapMs = gap
            if (gap > 34f) slow++
        }
        last = nanos
        drawn++
        cpuNanos += cpu
        inSecond++
        if (nanos - second >= 1_000_000_000L) {
            fpsNow = inSecond
            if (inSecond < lowestFps) lowestFps = inSecond
            if (inSecond > highestFps) highestFps = inSecond
            inSecond = 0
            second = nanos
        }
    }

    internal fun gpu(ms: Float) {
        if (ms <= 0f) return
        gpuMs += ms
        gpuCount++
    }
}

/** What the screen tells the 3D view, and what it says back. [ready] once she's been drawn; [failed] if 3D can't run. */
@Stable
class Mochi3DState {
    var ready by mutableStateOf(false)
        internal set
    var failed by mutableStateOf<String?>(null)
        internal set
    /** The clip she plays, looping. */
    var clip = "Idle"
    /** She's drawn at most this often: on a 120 Hz screen that's every other refresh. */
    var maxFps = 60
    val stats = Mochi3DStats()
}

/** Mochi in 3D, transparent round her. Drawn only while the screen is started; stops when it's hidden. */
@Composable
fun Mochi3D(state: Mochi3DState, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val glb by produceState<ByteBuffer?>(null) {
        val started = SystemClock.elapsedRealtime()
        value = withContext(Dispatchers.IO) {
            runCatching {
                check(MochiStage.ready()) { "Filament won't load on this phone" }
                val bytes = context.assets.open("pet/mochi.glb").use { it.readBytes() }
                ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes).also { it.flip() }
            }.onFailure { state.failed = it.message ?: "3D unavailable" }.getOrNull()
        }
        state.stats.readMs = SystemClock.elapsedRealtime() - started
    }
    val bytes = glb ?: return
    AndroidView(
        factory = { Mochi3DView(it, bytes, state).also { view -> lifecycle.addObserver(view) } },
        modifier = modifier,
        onRelease = { view ->
            lifecycle.removeObserver(view)
            view.release()
            state.ready = false
        },
    )
}

/**
 * A transparent TextureView that Filament draws into on the main thread, once per screen refresh (capped at
 * [Mochi3DState.maxFps]) while its screen is started.
 */
@SuppressLint("ViewConstructor")
internal class Mochi3DView(context: Context, glb: ByteBuffer, private val state: Mochi3DState) :
    TextureView(context), UiHelper.RendererCallback, Choreographer.FrameCallback, DefaultLifecycleObserver {
    private val born = SystemClock.elapsedRealtime()
    private val ui = UiHelper(UiHelper.ContextErrorPolicy.DONT_CHECK)
    private val displayHelper = DisplayHelper(context)
    private val stage: MochiStage? = runCatching { MochiStage(glb) }
        .onFailure {
            Log.w(TAG, "3D unavailable", it)
            state.failed = it.message ?: "3D unavailable"
        }.getOrNull()
    private var running = false
    private var clip = -1
    private var startNanos = 0L
    private var lastDraw = 0L

    init {
        state.stats.setupMs = SystemClock.elapsedRealtime() - born
        if (stage != null) {
            ui.isOpaque = false
            ui.renderCallback = this
            ui.attachTo(this)
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        if (running || stage == null) return
        running = true
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun onStop(owner: LifecycleOwner) = stop()

    private fun stop() {
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
    }

    override fun onNativeWindowChanged(surface: Surface) {
        val stage = stage ?: return
        stage.attach(surface, ui.swapChainFlags)
        display?.let { displayHelper.attach(stage.renderer, it) }
    }

    override fun onDetachedFromSurface() {
        displayHelper.detach()
        stage?.detach()
    }

    override fun onResized(width: Int, height: Int) {
        stage?.resize(width, height)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        Choreographer.getInstance().postFrameCallback(this)
        val stage = stage ?: return
        if (lastDraw != 0L && frameTimeNanos - lastDraw < 1_000_000_000L / state.maxFps - 2_000_000L) return
        val t = System.nanoTime()
        if (stage.load()) {
            clip = stage.clip(state.clip)
            state.stats.texturesMs = SystemClock.elapsedRealtime() - born
        }
        if (startNanos == 0L) startNanos = frameTimeNanos
        stage.pose(clip, (frameTimeNanos - startNanos) / 1e9f)
        val drawn = stage.draw(frameTimeNanos)
        if (drawn && stage.loaded && !state.ready) {
            // Once, so the load time includes compiling her shaders: wait for the GPU thread to finish the frame.
            stage.engine.flushAndWait()
            state.stats.firstFrameMs = SystemClock.elapsedRealtime() - born
            state.ready = true
        }
        if (drawn) lastDraw = frameTimeNanos
        state.stats.frame(frameTimeNanos, drawn, System.nanoTime() - t)
        if (drawn && state.stats.drawn % 10 == 0) state.stats.gpu(stage.gpuMs())
    }

    fun release() {
        stop()
        if (stage == null) return
        ui.detach()
        stage.destroy()
    }

    private companion object {
        const val TAG = "Mochi3D"
    }
}
