package app.pocketcalc

import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import app.pocketcalc.ui.Mochi3D
import app.pocketcalc.ui.Mochi3DState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.pocketcalc.pet.Anim
import app.pocketcalc.pet.Bunny
import app.pocketcalc.pet.BunnyFace
import app.pocketcalc.pet.BunnyMotion
import app.pocketcalc.pet.BunnyPart
import app.pocketcalc.pet.BunnyTuning
import app.pocketcalc.pet.Idle
import app.pocketcalc.pet.Rare
import kotlin.math.abs
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Debug builds only: Mochi on her own, with a button for every move and every mood, and sliders for every spring.
 * Touch her as on the pet screen. Nothing here touches the vault or the network.
 */
class BunnyLabActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A 3D run asked for from adb: see Mochi3DTest.kt.
        val run = if (intent.getStringExtra("run") == "mochi3d") {
            Mochi3DRun(intent.getBooleanExtra("brain", false), intent.getBooleanExtra("talk", false), intent.getIntExtra("seconds", 60), auto = true, intent.getIntExtra("maxfps", 60))
        } else null
        setContent { BunnyLab(run) }
    }
}

private val Room = Color(0xFF1A1426)
private val Panel = Color(0xFF241B33)
private val Ink = Color(0xFFF7F0FB)

@Composable
private fun BunnyLab(mochi3dRun: Mochi3DRun? = null) {
    // The speed test takes the whole screen, and the bunny's frame loop stops while it runs, so it doesn't skew the timing.
    var speedTest by remember { mutableStateOf(false) }
    if (speedTest) {
        SpeedTestScreen { speedTest = false }
        return
    }
    // So does the Filament Mochi's test (Mochi3DTest.kt).
    var testing3d by remember { mutableStateOf(mochi3dRun != null) }
    if (testing3d) {
        Mochi3DTestScreen(mochi3dRun) { testing3d = false }
        return
    }
    val context = LocalContext.current
    val bunny = remember { Bunny.load(context) }
    val motion = remember { BunnyMotion() }
    // The 3D bunny (the one Mochi's screen uses), with a switch back to 2D and a turn to look her over.
    val mochi3d = remember { Mochi3DState().also { it.actor.pose = motion.pose; it.allowSlow = true } }
    var in3d by remember { mutableStateOf(true) }
    var turn by remember { mutableFloatStateOf(0f) }
    var stage by remember { mutableStateOf(IntSize.Zero) }
    var clock by remember { mutableLongStateOf(0L) }
    var fps by remember { mutableIntStateOf(0) }
    var slowest by remember { mutableFloatStateOf(0f) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    // The same loop as the pet screen: only while visible, her clock stops when hidden.
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var last = -1L
            var frames = 0
            var windowStart = 0L
            var worst = 0L
            while (true) {
                val nanos = withFrameNanos { it }
                if (last >= 0) {
                    val dt = nanos - last
                    motion.advance(dt / 1_000_000_000f)
                    if (dt > worst) worst = dt
                    frames++
                }
                last = nanos
                clock = motion.pose.timeMs
                if (in3d && stage.height > 0) {
                    mochi3d.actor.turn = turn
                    mochi3d.groundX = stage.width / 2f
                    mochi3d.groundY = stage.height * 0.95f
                    mochi3d.height = stage.height * 0.92f * 0.88f
                }
                if (nanos - windowStart >= 1_000_000_000L) {
                    fps = frames
                    slowest = worst / 1_000_000f
                    frames = 0
                    worst = 0L
                    windowStart = nanos
                }
            }
        }
    }

    Column(Modifier.fillMaxSize().background(Room).safeDrawingPadding()) {
        val mode = when {
            !in3d -> "2D"
            mochi3d.failed != null -> "3D unavailable (${mochi3d.failed}), 2D"
            mochi3d.ready -> "3D ${mochi3d.stats.fpsNow} fps"
            else -> "3D starting"
        }
        Text("Bunny lab   $mode   $fps fps   slowest frame ${"%.1f".format(slowest)} ms", color = Ink, fontSize = 13.sp, modifier = Modifier.padding(8.dp))
        Box(Modifier.fillMaxWidth().height(320.dp).onSizeChanged { stage = it }) {
        if (in3d && mochi3d.failed == null) Mochi3D(mochi3d, Modifier.fillMaxSize())
        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val ground = Offset(size.width / 2f, size.height * 0.95f)
                        val height = size.height * 0.92f
                        val svg = height / 900f
                        fun side(x: Float) = ((x - ground.x) / (260f * svg)).coerceIn(-1f, 1f)
                        val part = bunny.hit(down.position, ground, height)
                        if (part != BunnyPart.NONE) {
                            mochi3d.touched()
                            motion.poke(part, side(down.position.x))
                        }
                        var travelled = 0f
                        var stroking = false
                        var hugged = false
                        var released = false
                        var lastMove = down.uptimeMillis
                        while (!released) {
                            val event = withTimeoutOrNull(16L) { awaitPointerEvent() }
                            val change = event?.changes?.firstOrNull { it.id == down.id }
                            if (event != null && (change == null || !change.pressed)) {
                                released = true
                            } else if (change != null) {
                                val delta = change.position - change.previousPosition
                                travelled += abs(delta.x) + abs(delta.y)
                                motion.lookAt((change.position.x - ground.x) / (size.width / 2f), (change.position.y - size.height * 0.4f) / (size.height / 2f))
                                if (travelled > viewConfiguration.touchSlop && !hugged) {
                                    change.consume()
                                    stroking = true
                                    motion.hold(0f)
                                    val speed = (abs(delta.x) + abs(delta.y)) / svg / ((change.uptimeMillis - lastMove).coerceAtLeast(1L) / 1000f)
                                    motion.stroke(delta.x / svg, side(change.position.x), speed)
                                    motion.showFace(BunnyFace.CALM, 400)
                                    lastMove = change.uptimeMillis
                                }
                            }
                            if (!released && !stroking && !hugged && part != BunnyPart.NONE) {
                                val held = SystemClock.uptimeMillis() - down.uptimeMillis
                                motion.hold((held / 450f).coerceAtMost(1f))
                                if (held >= 450) {
                                    hugged = true
                                    motion.hold(0f)
                                    motion.play(Anim.HEART_EYES)
                                }
                            }
                        }
                        motion.hold(0f)
                        motion.lookDone()
                        if (stroking) {
                            motion.strokeEnd()
                        } else if (!hugged) {
                            when (part) {
                                BunnyPart.EAR_LEFT, BunnyPart.EAR_RIGHT -> motion.showFace(BunnyFace.SURPRISED, 600)
                                BunnyPart.HEAD -> motion.showFace(BunnyFace.CALM, 1_100)
                                BunnyPart.BELLY -> {
                                    motion.showFace(BunnyFace.PLAYFUL, 900)
                                    motion.play(Anim.WIGGLE)
                                }
                                BunnyPart.FEET -> {
                                    motion.showFace(BunnyFace.EXCITED, 700)
                                    motion.play(Anim.BOUNCE)
                                }
                                BunnyPart.NONE -> Unit
                            }
                        }
                    }
                },
        ) {
            // Reading the clock redraws her every frame (in 2D, or until 3D is up).
            if (clock >= 0L && !(in3d && mochi3d.ready)) bunny.draw(this, motion.pose, Offset(size.width / 2f, size.height * 0.95f), size.height * 0.92f)
        }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 8.dp)) {
            Text("Turn her ${turn.toInt()}°", color = Ink, fontSize = 13.sp, modifier = Modifier.width(110.dp))
            Slider(value = turn, onValueChange = { turn = it }, valueRange = -180f..180f, modifier = Modifier.weight(1f))
        }

        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Buttons(listOf("Speed test" to { speedTest = true }, (if (in3d) "show 2D" else "show 3D") to { in3d = !in3d }, "face us" to { turn = 0f }, "3D test" to { testing3d = true }))
            Label("Moves")
            Buttons(Anim.entries.map { it.id to { if (in3d) mochi3d.play(it, motion) else motion.play(it) } })
            Label("Rare moments")
            Buttons(Rare.entries.map { it.name.lowercase() to { motion.play(it) } })
            Label("Her own life (any touch pauses it for 8 s)")
            Buttons(Idle.entries.map { it.name.lowercase() to { motion.startIdle(it) } } + ("none" to { motion.startIdle(null) }))
            Label("Moods")
            Buttons(BunnyFace.entries.map { it.name.lowercase() to { motion.mood = it } })
            Buttons(
                listOf(
                    "droop 0" to { motion.droop = 0f },
                    "droop 1" to { motion.droop = 1f },
                    "hiding" to { motion.hidingSomething = !motion.hidingSomething },
                    "reset" to { motion.reset() },
                ),
            )
            Label("Springs (stiffness, damping)")
            for (spring in BunnyTuning.all) SpringSliders(spring)
        }
    }
}

@Composable
private fun Label(text: String) = Text(text, color = Ink, fontSize = 15.sp, modifier = Modifier.padding(top = 6.dp))

@Composable
private fun Buttons(items: List<Pair<String, () -> Unit>>) {
    for (row in items.chunked(4)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            for ((label, action) in row) {
                Button(
                    onClick = action,
                    colors = ButtonDefaults.buttonColors(containerColor = Panel, contentColor = Ink),
                    modifier = Modifier.weight(1f),
                ) { Text(label, fontSize = 11.sp, maxLines = 1) }
            }
            repeat(4 - row.size) { androidx.compose.foundation.layout.Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun SpringSliders(spring: BunnyTuning.Spring) {
    var stiffness by remember { mutableFloatStateOf(spring.stiffness) }
    var damping by remember { mutableFloatStateOf(spring.damping) }
    Text("${spring.name}: stiffness ${stiffness.toInt()} (default ${spring.defaultStiffness.toInt()}), damping ${"%.1f".format(damping)} (default ${spring.defaultDamping})", color = Ink, fontSize = 12.sp)
    Slider(value = stiffness, onValueChange = { stiffness = it; spring.stiffness = it }, valueRange = 10f..600f)
    Slider(value = damping, onValueChange = { damping = it; spring.damping = it }, valueRange = 0f..40f)
}
