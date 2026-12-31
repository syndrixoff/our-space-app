package app.pocketcalc

import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import app.pocketcalc.pet3d.MochiTuning
import app.pocketcalc.pet3d.SpringTuning
import app.pocketcalc.ui.Mochi3D
import app.pocketcalc.ui.Mochi3DEffects
import app.pocketcalc.ui.PetTouch
import app.pocketcalc.ui.petTouches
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
        // --ez voice true: the 10-reply voice test runs as soon as the brain is loaded (results in logcat, MochiVoice).
        val voiceTest = intent.getBooleanExtra("voice", false)
        // --ez live true: the voice test shows her words as they are written, as her screen does (first words, then the whole line).
        val liveWords = intent.getBooleanExtra("live", false)
        // --ei soak 600: for that many seconds, logs the 3D numbers once a minute (logcat, MochiSoak; numbers only).
        val soak = intent.getIntExtra("soak", 0)
        val batteryTest = intent.getBooleanExtra("battery", false)
        // --ez tortest true: the Tor transport end to end on this phone (TorSelfTest.kt).
        if (intent.getBooleanExtra("tortest", false) && savedInstanceState == null) TorSelfTest.run(applicationContext)
        val run = if (intent.getStringExtra("run") == "mochi3d") {
            Mochi3DRun(intent.getBooleanExtra("brain", false), intent.getBooleanExtra("talk", false), intent.getIntExtra("seconds", 60), auto = true, intent.getIntExtra("maxfps", 60))
        } else null
        setContent { BunnyLab(run, voiceTest, soak, batteryTest, liveWords) }
    }
}

private val Room = Color(0xFF1A1426)
private val Panel = Color(0xFF241B33)
private val Ink = Color(0xFFF7F0FB)

@Composable
private fun BunnyLab(mochi3dRun: Mochi3DRun? = null, voiceTest: Boolean = false, soakSeconds: Int = 0, batteryTest: Boolean = false, liveWords: Boolean = false) {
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
    var lastTouch by remember { mutableStateOf("none") }
    // Her voice, as on her screen: the brain held open while the lab shows.
    val voice = remember { LabVoice(context) }
    // Battery use, 2D vs 3D idle (LabBattery.kt); --ez battery true starts it from adb.
    val battery = remember { LabBattery(context) }
    val labView = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.SideEffect { labView.keepScreenOn = battery.running }
    LaunchedEffect(batteryTest) {
        // Once per app run: reopening the lab mustn't start it over.
        if (batteryTest && !LabBattery.started) {
            LabBattery.started = true
            battery.run(mochi3d) { in3d = it }
        }
    }
    val voiceScope = rememberCoroutineScope()
    androidx.compose.runtime.DisposableEffect(Unit) {
        voice.open()
        onDispose { voice.close() }
    }
    LaunchedEffect(soakSeconds) {
        if (soakSeconds <= 0) return@LaunchedEffect
        val s = mochi3d.stats
        var worst = 0f
        var slowFrames = 0
        var frames = 0
        var seconds = 0f
        for (minute in 1..(soakSeconds + 59) / 60) {
            s.reset()
            kotlinx.coroutines.delay(60_000)
            val m = withContext(kotlinx.coroutines.Dispatchers.IO) { android.os.Debug.MemoryInfo().also { android.os.Debug.getMemoryInfo(it) } }
            worst = maxOf(worst, s.worstGapMs)
            slowFrames += s.slow
            frames += s.drawn
            seconds += s.seconds
            android.util.Log.i(
                "MochiSoak",
                "minute $minute: %.1f fps (busy %d%%), slow %d, worst %.0f ms, reaction %.0f ms (slowest %.0f), PSS %d MB, 3D starts %d"
                    .format(s.averageFps, if (s.drawn > 0) s.busyFrames * 100 / s.drawn else 0, s.slow, s.worstGapMs, mochi3d.reactionMs, mochi3d.slowestReactionMs, m.totalPss / 1024, s.starts),
            )
        }
        android.util.Log.i("MochiSoak", "done: %.1f fps average, %d slow frames of %d, worst pause %.0f ms".format(if (seconds > 0f) frames / seconds else 0f, slowFrames, frames, worst))
    }
    LaunchedEffect(voiceTest) {
        if (!voiceTest) return@LaunchedEffect
        val t = SystemClock.elapsedRealtime()
        while (!app.pocketcalc.pet.PetModelHost.loaded && SystemClock.elapsedRealtime() - t < 90_000) kotlinx.coroutines.delay(200)
        voice.live = liveWords
        voice.ten(motion, mochi3d)
    }
    // Moves at a quarter speed, to look at them closely.
    var slowMotion by remember { mutableStateOf(false) }
    // The phone's tilt, faked for the emulator: sideways gravity, or null to use the real sensor.
    var labTilt by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(mochi3d) {
        mochi3d.actor.onLanded = {
            motion.showFace(BunnyFace.HAPPY, 800)
            motion.play(Anim.WIGGLE)
        }
    }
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
                // During the battery test the lab paces itself like Mochi's screen: 30 frames a second when idle.
                if (battery.running && last >= 0 && !motion.busy && nanos - last < 31_000_000L) continue
                if (last >= 0) {
                    val dt = nanos - last
                    motion.advance(dt / 1_000_000_000f * if (slowMotion) 0.25f else 1f)
                    if (dt > worst) worst = dt
                    frames++
                }
                last = nanos
                clock = motion.pose.timeMs
                if (in3d && stage.height > 0) {
                    mochi3d.tiltFromSensor = labTilt == null
                    labTilt?.let { mochi3d.actor.physics.tilt(it, -1f) }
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
            mochi3d.ready -> "3D ${mochi3d.stats.fpsNow} fps, touch to frame ${"%.0f".format(mochi3d.reactionMs)} ms (slowest ${"%.0f".format(mochi3d.slowestReactionMs)})"
            else -> "3D starting"
        }
        Text("Bunny lab   $mode   $fps fps   slowest frame ${"%.1f".format(slowest)} ms", color = Ink, fontSize = 13.sp, modifier = Modifier.padding(8.dp))
        Box(Modifier.fillMaxWidth().height(320.dp).onSizeChanged { stage = it }) {
        if (in3d && mochi3d.failed == null) {
            Mochi3D(mochi3d, Modifier.fillMaxSize())
            Mochi3DEffects(mochi3d, motion.pose, Modifier.fillMaxSize())
        }
        if (voice.said.isNotEmpty()) {
            Text(voice.said.take(voice.shown), color = Ink, fontSize = 14.sp, modifier = Modifier.align(Alignment.TopCenter).padding(8.dp).background(Panel).padding(8.dp))
        }
        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(in3d) {
                    // The same touches as on Mochi's screen (PetTouch.kt).
                    fun ground() = Offset(size.width / 2f, size.height * 0.95f)
                    fun height() = size.height * 0.92f
                    fun side(x: Float) = ((x - ground().x) / (260f * height() / 900f)).coerceIn(-1f, 1f)
                    petTouches(
                        hit = { bunny.hit(it, ground(), height()) },
                        touch = object : PetTouch {
                            override fun landed(part: BunnyPart, at: Offset) {
                                mochi3d.touched()
                                motion.poke(part, side(at.x))
                                when (part) {
                                    BunnyPart.EAR_LEFT -> mochi3d.actor.flickEar(right = false)
                                    BunnyPart.EAR_RIGHT -> mochi3d.actor.flickEar(right = true)
                                    else -> mochi3d.actor.jiggle(0.6f)
                                }
                                lastTouch = "landed on ${part.name.lowercase()}"
                            }

                            override fun holding(progress: Float) = motion.hold(progress)

                            override fun hugged() {
                                motion.play(Anim.HEART_EYES)
                                lastTouch = "hug"
                            }

                            override fun stroked(delta: Offset, at: Offset, millis: Long) {
                                val svg = height() / 900f
                                val speed = (abs(delta.x) + abs(delta.y)) / svg / (millis / 1000f)
                                motion.stroke(delta.x / svg, side(at.x), speed)
                                motion.showFace(BunnyFace.CALM, 400)
                                lastTouch = "stroke"
                            }

                            override fun strokeEnded() = motion.strokeEnd()

                            override fun tickled() {
                                motion.showFace(BunnyFace.PLAYFUL, 1_200)
                                motion.play(Anim.WIGGLE)
                                mochi3d.actor.jiggle(0.8f)
                                lastTouch = "tickle"
                            }

                            override fun tapped(part: BunnyPart) {
                                lastTouch = "tap on ${part.name.lowercase()}"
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

                            override fun pick(at: Offset): Boolean {
                                if (!(in3d && mochi3d.ready) || !mochi3d.grab(at.x, at.y)) return false
                                motion.showFace(BunnyFace.SURPRISED, 60_000)
                                lastTouch = "picked up"
                                return true
                            }

                            override fun carried(at: Offset) = mochi3d.drag(at.x, at.y)

                            override fun dropped() {
                                motion.showFace(BunnyFace.SURPRISED, 900)
                                mochi3d.release()
                                lastTouch = "thrown"
                            }

                            override fun pointing(at: Offset?) {
                                if (at == null) motion.lookDone() else motion.lookAt((at.x - ground().x) / (size.width / 2f), (at.y - size.height * 0.4f) / (size.height / 2f))
                            }
                        },
                    )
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
            Buttons(
                listOf(
                    (if (slowMotion) "normal speed" else "slow motion") to { slowMotion = !slowMotion },
                    "battery test" to { if (!battery.running) voiceScope.launch { battery.run(mochi3d) { in3d = it } } },
                ),
            )
            if (battery.line.isNotEmpty()) Text(battery.line, color = Ink, fontSize = 13.sp)
            Label("Moves")
            Buttons(Anim.entries.map { it.id to { if (in3d) mochi3d.play(it, motion) else motion.play(it) } })
            Label("Rare moments")
            Buttons(Rare.entries.map { it.name.lowercase() to { motion.play(it) } })
            Label("Her own life (any touch pauses it for 8 s)")
            Buttons(Idle.entries.map { it.name.lowercase() to { motion.startIdle(it) } } + ("none" to { motion.startIdle(null) }))
            Label("Moods")
            Buttons(BunnyFace.entries.take(10).map { it.name.lowercase() to { motion.feel(it) } })
            Buttons(
                listOf(
                    "droop 0" to { motion.droop = 0f },
                    "droop 1" to { motion.droop = 1f },
                    "hiding" to { motion.hidingSomething = !motion.hidingSomething },
                    "reset" to { motion.reset() },
                ),
            )
            Label("Her voice: ${voice.info}")
            Buttons(
                listOf(
                    "fed" to app.pocketcalc.pet.PetCue.FED, "hugged" to app.pocketcalc.pet.PetCue.HUGGED,
                    "poked" to app.pocketcalc.pet.PetCue.POKED, "message" to app.pocketcalc.pet.PetCue.MESSAGE_RECEIVED,
                    "sos" to app.pocketcalc.pet.PetCue.SOS_RECEIVED,
                ).map { (label, cue) ->
                    label to { if (!voice.busy) voiceScope.launch { voice.say(cue, if (cue == app.pocketcalc.pet.PetCue.SOS_RECEIVED) app.pocketcalc.pet.By.PARTNER else app.pocketcalc.pet.By.YOU, motion, mochi3d) } }
                } + ("10 replies" to { if (!voice.busy) voiceScope.launch { voice.ten(motion, mochi3d) } }),
            )
            Label("3D physics: ${mochi3d.actor.physics.body.state.name.lowercase()}${if (mochi3d.actor.physics.dizzy > 0f) ", dizzy" else ""}${if (mochi3d.actor.physics.asleep) ", springs asleep" else ""} · last touch: $lastTouch")
            Text("Pick her up: hold her a moment, then move (or flick her). Let go to drop or throw.", color = Ink, fontSize = 12.sp)
            Buttons(
                listOf(
                    "drop" to { mochi3d.toss(0f, 1.3f, 0f, 0f) },
                    "throw left" to { mochi3d.toss(0.3f, 0.9f, -7f, 6f) },
                    "throw right" to { mochi3d.toss(-0.3f, 0.9f, 7f, 6f) },
                    "shake (dizzy)" to { mochi3d.actor.physics.shaken(); mochi3d.wake(3_000) },
                    "tilt left" to { labTilt = -0.5f },
                    "tilt right" to { labTilt = 0.5f },
                    "level" to { labTilt = null },
                    "poke" to { mochi3d.actor.jiggle(1f); mochi3d.wake() },
                ),
            )
            Label("3D springs (Hz, damping) and gravity")
            for (spring in MochiTuning.all) TuningSliders(spring)
            GravitySlider()
            Buttons(listOf("defaults" to { MochiTuning.reset() }))
            Label("2D springs (stiffness, damping)")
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
private fun TuningSliders(spring: SpringTuning) {
    var hz by remember(spring.hz) { mutableFloatStateOf(spring.hz) }
    var damping by remember(spring.damping) { mutableFloatStateOf(spring.damping) }
    Text("${spring.name}: ${"%.1f".format(hz)} Hz (default ${spring.defaultHz}), damping ${"%.2f".format(damping)} (default ${spring.defaultDamping})", color = Ink, fontSize = 12.sp)
    Slider(value = hz, onValueChange = { hz = it; spring.hz = it }, valueRange = 0.5f..10f)
    Slider(value = damping, onValueChange = { damping = it; spring.damping = it }, valueRange = 0.05f..1f)
}

@Composable
private fun GravitySlider() {
    var g by remember(MochiTuning.gravity) { mutableFloatStateOf(MochiTuning.gravity) }
    Text("gravity: ${"%.0f".format(g)} (default ${MochiTuning.DEFAULT_GRAVITY.toInt()})", color = Ink, fontSize = 12.sp)
    Slider(value = g, onValueChange = { g = it; MochiTuning.gravity = it }, valueRange = 0f..60f)
}

@Composable
private fun SpringSliders(spring: BunnyTuning.Spring) {
    var stiffness by remember { mutableFloatStateOf(spring.stiffness) }
    var damping by remember { mutableFloatStateOf(spring.damping) }
    Text("${spring.name}: stiffness ${stiffness.toInt()} (default ${spring.defaultStiffness.toInt()}), damping ${"%.1f".format(damping)} (default ${spring.defaultDamping})", color = Ink, fontSize = 12.sp)
    Slider(value = stiffness, onValueChange = { stiffness = it; spring.stiffness = it }, valueRange = 10f..600f)
    Slider(value = damping, onValueChange = { damping = it; spring.damping = it }, valueRange = 0f..40f)
}
