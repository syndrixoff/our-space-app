package app.pocketcalc.ui

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.Surface
import android.view.TextureView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.pocketcalc.pet.Anim
import app.pocketcalc.pet.BunnyActs
import app.pocketcalc.pet.BunnyMotion
import app.pocketcalc.pet.Move
import app.pocketcalc.pet3d.MochiActor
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
    /** How many times 3D was started (it's freed whenever the screen is hidden). */
    var starts = 0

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
    /** Frames drawn at the busy rate (60) rather than the idle one (30). */
    var busyFrames = 0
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
        drawn = 0; skipped = 0; slow = 0; worstGapMs = 0f; cpuNanos = 0L; gpuMs = 0.0; gpuCount = 0; busyFrames = 0
        started = 0L; last = 0L; second = 0L; inSecond = 0; lowestFps = Int.MAX_VALUE; highestFps = 0
    }

    internal fun frame(nanos: Long, wasDrawn: Boolean, cpu: Long, busy: Boolean) {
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
        if (busy) busyFrames++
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

/**
 * What the screen tells the 3D view, and what it says back. [ready] once she's been drawn (until then, and whenever
 * it's false, draw her in 2D); [failed] if 3D can't run here or was too slow.
 */
@Stable
class Mochi3DState {
    var ready by mutableStateOf(false)
        internal set
    var failed by mutableStateOf<String?>(null)
        internal set
    /** Her 3D acting. Give it her 2D engine's pose ([MochiActor.pose]); play clips on it. */
    val actor = MochiActor()
    /** Where her feet are in the view, px, and how tall she is (feet to ear tips). */
    var groundX = 0f
    var groundY = 0f
    var height = 0f
    /** The most she's drawn per second while busy; idle, half that. */
    var maxFps = 60
    /** Bunny lab: never fall back to 2D for being slow (the emulator is). */
    var allowSlow = false
    val stats = Mochi3DStats()
    /** Bumped every frame she's drawn, so effects over her redraw with her. */
    var frame by mutableLongStateOf(0L)
        internal set
    /** Her face on screen this frame (MochiStage.anchors): eyes, cheeks, crown, mouth, then px per scene unit. */
    val anchors = FloatArray(13)
    private var busyUntil = 0L
    internal var view: Mochi3DView? = null

    /** Something's happening (a touch, a move): she's drawn at the full rate for the next [millis]. */
    fun wake(millis: Long = 1_500) {
        busyUntil = maxOf(busyUntil, SystemClock.uptimeMillis() + millis)
    }

    internal val busy: Boolean get() = actor.busy || SystemClock.uptimeMillis() < busyUntil

    /**
     * Plays [anim]: in 3D from her own clip when there is one ([motion] shows the move's face meanwhile), otherwise
     * as [motion]'s planned move (2D, and the 3D moves built live).
     */
    fun play(anim: Anim, motion: BunnyMotion) {
        val seconds = if (ready && !motion.still) actor.play(anim) else 0f
        if (seconds > 0f) {
            BunnyActs.face(Move.of(anim))?.let { motion.showFace(it, (seconds * 1000).toInt()) }
            wake((seconds * 1000).toLong())
        } else {
            // A move built live takes over from any clip she's in.
            actor.stopClip()
            motion.play(anim)
            wake()
        }
    }

    /** A touch: any clip she's in gives way at once (blending), and she's drawn at the full rate. */
    fun touched() {
        actor.stopClip()
        wake()
        touchedAt = System.nanoTime()
    }

    internal var touchedAt = 0L
    /** From a finger landing to her next frame on screen, ms: the last one and the slowest so far. */
    var reactionMs = -1f
        internal set
    var slowestReactionMs = 0f
        internal set

    private val scene = FloatArray(3)

    /**
     * Picks her up if ([px], [py]) (view px) is on her: she hangs from the finger. False if the finger missed her or
     * 3D isn't up.
     */
    fun grab(px: Float, py: Float): Boolean {
        val stage = view?.stage?.takeIf { it.loaded } ?: return false
        stage.toScene(px, py, 0.1f, scene)
        val body = actor.physics.body
        val up = scene[1] - stage.floor - body.y
        if (kotlin.math.abs(scene[0] - body.x) > stage.tall * 0.4f || up < 0f || up > stage.tall) return false
        actor.grab(scene[0], scene[1] - stage.floor, up)
        wake(3_000)
        return true
    }

    /** The finger holding her moved to ([px], [py]). */
    fun drag(px: Float, py: Float) {
        val stage = view?.stage?.takeIf { it.loaded } ?: return
        stage.toScene(px, py, 0.1f, scene)
        actor.drag(scene[0], scene[1] - stage.floor)
        wake(3_000)
    }

    /** The phone's tilt leans her ears and scarf (off in Bunny lab while it fakes a tilt). */
    var tiltFromSensor = true

    /** Throws her from ([x], [y]) scene units off her spot at ([vx], [vy]) per second (Bunny lab). */
    fun toss(x: Float, y: Float, vx: Float, vy: Float) {
        actor.stopClip()
        actor.physics.wake()
        actor.physics.body.fling(x, y, vx, vy)
        wake(4_000)
    }

    /** Let go: she flies with the finger's speed, lands, shakes it off and hops home. */
    fun release() {
        actor.release()
        wake(4_000)
    }

    /** Where the scene point shows on the view, px (into [out], 2); false while 3D isn't up. */
    fun toScreen(x: Float, y: Float, z: Float, out: FloatArray): Boolean = view?.stage?.takeIf { it.loaded }?.toScreen(x, y, z, out) != null
}

/** Mochi in 3D, transparent round her. Drawn only while the screen is started; hidden, it's stopped and freed. */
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
    if (state.failed != null) return
    AndroidView(
        factory = { Mochi3DView(it, bytes, state).also { view -> lifecycle.addObserver(view) } },
        modifier = modifier,
        onRelease = { view ->
            lifecycle.removeObserver(view)
            view.release()
        },
    )
}

/**
 * A transparent TextureView that Filament draws into on the main thread, once per screen refresh up to
 * [Mochi3DState.maxFps] while she's busy and half that while she's idle. It runs only while its screen is started;
 * when the screen stops, Filament and her model are destroyed, and made again when it starts.
 */
@SuppressLint("ViewConstructor")
internal class Mochi3DView(context: Context, private val glb: ByteBuffer, private val state: Mochi3DState) :
    TextureView(context), UiHelper.RendererCallback, Choreographer.FrameCallback, DefaultLifecycleObserver, SensorEventListener {
    private val ui = UiHelper(UiHelper.ContextErrorPolicy.DONT_CHECK)
    private val displayHelper = DisplayHelper(context)
    // The phone's tilt leans her ears and scarf; a hard shake makes her dizzy. Listened to only while she's shown.
    private val sensors = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val accelerometer = sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val calm = FloatArray(3)
    private var jolts = 0
    private var firstJolt = 0L
    internal var stage: MochiStage? = null
        private set
    private var surface: Surface? = null
    private var surfaceWidth = 0
    private var surfaceHeight = 0
    private var running = false
    private var born = 0L
    private var lastDraw = 0L
    private var lastFrame = 0L
    // Too slow here: frames counted over windows once she's settled in.
    private var windowStart = 0L
    private var windowFrames = 0
    private var slowWindows = 0

    init {
        state.view = this
        ui.isOpaque = false
        ui.renderCallback = this
        ui.attachTo(this)
    }

    override fun onStart(owner: LifecycleOwner) {
        if (running || state.failed != null) return
        if (stage == null) start()
        if (stage == null) return
        running = true
        lastFrame = 0L
        Choreographer.getInstance().postFrameCallback(this)
        accelerometer?.let { sensors?.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    override fun onStop(owner: LifecycleOwner) {
        stop()
        // Hidden: give back everything 3D holds. She's made again (2D meanwhile) when the screen comes back.
        free()
    }

    private fun start() {
        born = SystemClock.elapsedRealtime()
        stage = runCatching { MochiStage(glb) }
            .onFailure {
                Log.w(TAG, "3D unavailable", it)
                state.failed = it.message ?: "3D unavailable"
            }.getOrNull()
        val stage = stage ?: return
        state.stats.setupMs = SystemClock.elapsedRealtime() - born
        Log.i(TAG, "3D started")
        state.stats.texturesMs = -1L
        state.stats.firstFrameMs = -1L
        state.stats.starts++
        windowStart = 0L
        slowWindows = 0
        if (surfaceWidth > 0) stage.resize(surfaceWidth, surfaceHeight)
        surface?.let { attach(stage, it) }
    }

    private fun stop() {
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
        sensors?.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val v = event.values
        // Gravity, smoothed out of the readings; what's left over is the phone being moved.
        for (i in 0 until 3) calm[i] += (v[i] - calm[i]) * 0.1f
        val jerk = kotlin.math.sqrt((v[0] - calm[0]) * (v[0] - calm[0]) + (v[1] - calm[1]) * (v[1] - calm[1]) + (v[2] - calm[2]) * (v[2] - calm[2]))
        // The readings push up against gravity: gravity itself points the other way, in the screen's plane.
        if (state.tiltFromSensor) state.actor.physics.tilt(-calm[0], -calm[1])
        if (jerk > SHAKE) {
            val now = SystemClock.uptimeMillis()
            if (now - firstJolt > 1_000) {
                firstJolt = now
                jolts = 0
            }
            if (++jolts >= 3) {
                jolts = 0
                state.actor.physics.shaken()
                state.wake(3_000)
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun free() {
        if (stage != null) Log.i(TAG, "3D freed")
        state.ready = false
        displayHelper.detach()
        stage?.destroy()
        stage = null
    }

    private fun attach(stage: MochiStage, surface: Surface) {
        stage.attach(surface, ui.swapChainFlags)
        display?.let { displayHelper.attach(stage.renderer, it) }
    }

    override fun onNativeWindowChanged(surface: Surface) {
        this.surface = surface
        stage?.let { attach(it, surface) }
    }

    override fun onDetachedFromSurface() {
        surface = null
        displayHelper.detach()
        stage?.detach()
    }

    override fun onResized(width: Int, height: Int) {
        surfaceWidth = width
        surfaceHeight = height
        stage?.resize(width, height)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        Choreographer.getInstance().postFrameCallback(this)
        val stage = stage ?: return
        val busy = state.busy
        val cap = if (busy) state.maxFps else state.maxFps / 2
        if (lastDraw != 0L && frameTimeNanos - lastDraw < 1_000_000_000L / cap - 2_000_000L) return
        val t = System.nanoTime()
        if (stage.load()) state.stats.texturesMs = SystemClock.elapsedRealtime() - born
        val seconds = if (lastFrame == 0L) 0f else (frameTimeNanos - lastFrame) / 1e9f
        lastFrame = frameTimeNanos
        if (state.height > 0f) {
            stage.place(state.groundX, state.groundY, state.height)
        } else {
            // Not placed by the screen: standing at the bottom middle of the view, 80% of its height.
            stage.place(surfaceWidth / 2f, surfaceHeight * 0.95f, surfaceHeight * 0.8f)
        }
        stage.animate(state.actor, seconds)
        val drawn = stage.draw(frameTimeNanos)
        if (drawn && stage.loaded && !state.ready) {
            // Once, so the load time includes compiling her shaders: wait for the GPU thread to finish the frame.
            stage.engine.flushAndWait()
            state.stats.firstFrameMs = SystemClock.elapsedRealtime() - born
            state.ready = true
        }
        if (drawn && state.touchedAt != 0L) {
            state.reactionMs = (System.nanoTime() - state.touchedAt) / 1e6f
            state.slowestReactionMs = maxOf(state.slowestReactionMs, state.reactionMs)
            state.touchedAt = 0L
        }
        if (drawn) {
            lastDraw = frameTimeNanos
            stage.anchors.copyInto(state.anchors)
            state.frame = frameTimeNanos
        }
        state.stats.frame(frameTimeNanos, drawn, System.nanoTime() - t, busy)
        if (drawn && state.stats.drawn % 10 == 0) state.stats.gpu(stage.gpuMs())
        if (drawn && state.ready) checkSpeed(frameTimeNanos)
    }

    /** Below 18 fps for two 4 s windows in a row (after 6 s settling in), she goes back to 2D for this visit. */
    private fun checkSpeed(nanos: Long) {
        if (state.allowSlow) return
        if (windowStart == 0L) {
            windowStart = nanos + 6_000_000_000L
            windowFrames = 0
            return
        }
        if (nanos < windowStart) return
        windowFrames++
        val seconds = (nanos - windowStart) / 1e9f
        if (seconds < 4f) return
        slowWindows = if (windowFrames / seconds < 18f) slowWindows + 1 else 0
        windowStart = nanos
        windowFrames = 0
        if (slowWindows >= 2) {
            Log.w(TAG, "3D too slow here, back to 2D")
            state.failed = "too slow on this phone"
            stop()
            free()
        }
    }

    fun release() {
        stop()
        free()
        ui.detach()
        if (state.view === this) state.view = null
    }

    private companion object {
        const val TAG = "Mochi3D"
        /** m/s² of jolt, three within a second, to make her dizzy. */
        const val SHAKE = 14f
    }
}
