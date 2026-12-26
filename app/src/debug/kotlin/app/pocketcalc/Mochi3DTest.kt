package app.pocketcalc

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketcalc.pet.PetBrain
import app.pocketcalc.pet.PetModelHost
import app.pocketcalc.pet.PetPrompt
import app.pocketcalc.pet.PetRules
import app.pocketcalc.ui.Mochi3D
import app.pocketcalc.ui.Mochi3DState
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * Debug builds only: step 1 of the 3D pet. Mochi (assets/pet/mochi.glb, drawn by Filament) plays Idle over a striped
 * wall, so it shows she's transparent round her, with the numbers that matter: fps, frame times, memory, load time.
 * The AI brain can be loaded, or kept talking, meanwhile. Each result is also written to logcat under "Mochi3DTest":
 * numbers only, never a reply.
 *
 * From a computer, the phone unlocked:
 *   adb shell am start -S -n app.pocketcalc.debug/app.pocketcalc.BunnyLabActivity --es run mochi3d --ez brain true --ez talk false --ei seconds 60
 * --ei maxfps 120 lifts the usual 60 fps cap, to see how much room the GPU has left.
 */

/** One run: with the brain loaded (and talking) or not, measured for [seconds] after a 5 s warm-up. */
class Mochi3DRun(val brain: Boolean, val talk: Boolean, val seconds: Int, val auto: Boolean, val maxFps: Int = 60)

private val Ink = Color(0xFFF7F0FB)
private val Panel = Color(0xFF241B33)
private const val TAG = "Mochi3DTest"

private class Memory(val pssMb: Int, val nativeMb: Int, val graphicsMb: Int) {
    override fun toString() = "PSS $pssMb MB (native $nativeMb, graphics $graphicsMb)"

    companion object {
        /** Reads smaps: slow, so never during a measurement. */
        suspend fun now(): Memory = withContext(Dispatchers.IO) {
            val m = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
            fun stat(name: String) = (m.getMemoryStat(name)?.toIntOrNull() ?: -1024) / 1024
            Memory(m.totalPss / 1024, stat("summary.native-heap"), stat("summary.graphics"))
        }
    }
}

private class Bench(private val context: Context) {
    val mochi = Mochi3DState()
    var show3d by mutableStateOf(false)
    var line by mutableStateOf("Ready")
    var running by mutableStateOf(false)
    val results = mutableStateListOf<String>()
    /** This screen holds the shared brain open (PetModelHost) while a run wants it. */
    private var holding = false
    @Volatile private var talking = false
    @Volatile var replies = 0
    private var talker: Thread? = null

    private fun log(text: String) {
        results += text
        Log.i(TAG, text)
    }

    private fun batteryC(): Float =
        (context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -10) ?: -10) / 10f

    suspend fun run(r: Mochi3DRun) {
        running = true
        stopTalking()
        show3d = false
        line = "3D off, settling 3 s"
        delay(3_000)
        val before = Memory.now()
        mochi.maxFps = r.maxFps
        log("run: brain=${r.brain} talk=${r.talk} ${r.seconds} s, cap ${r.maxFps} fps · battery ${batteryC()} °C\nbefore 3D: $before")
        if (r.brain && !PetModelHost.loaded) {
            line = "Loading the AI brain"
            val t = SystemClock.elapsedRealtime()
            if (!holding) PetModelHost.open(context)
            holding = true
            while (!PetModelHost.loaded && SystemClock.elapsedRealtime() - t < 120_000) delay(100)
            if (!PetModelHost.loaded) {
                log("AI brain: not on this phone or didn't load (push it with tools/push_pet_model.ps1 -Debug)")
                running = false
                return
            }
            log("AI brain loaded in ${SystemClock.elapsedRealtime() - t} ms · ${Memory.now()}")
        } else if (!r.brain && PetModelHost.loaded) {
            if (holding) PetModelHost.close()
            holding = false
            withContext(Dispatchers.IO) { PetModelHost.unloadNow() }
        }

        line = "Starting 3D"
        val t = SystemClock.elapsedRealtime()
        show3d = true
        while (!mochi.ready && mochi.failed == null && SystemClock.elapsedRealtime() - t < 30_000) delay(50)
        val s = mochi.stats
        if (!mochi.ready) {
            log("3D failed: ${mochi.failed ?: "not drawn after 30 s"}")
            running = false
            return
        }
        log("load: read ${s.readMs} ms, Filament + parse ${s.setupMs} ms, textures ${s.texturesMs} ms, first frame ${s.firstFrameMs} ms (from view start); ${SystemClock.elapsedRealtime() - t} ms from asking")

        if (r.talk) startTalking()
        line = "Warming up 5 s"
        delay(5_000)
        s.reset()
        val startReplies = replies
        val end = SystemClock.elapsedRealtime() + r.seconds * 1000L
        while (SystemClock.elapsedRealtime() < end) {
            line = "Measuring: ${(end - SystemClock.elapsedRealtime()) / 1000} s left · ${s.fpsNow} fps now · avg ${"%.1f".format(s.averageFps)}" +
                if (r.talk) " · replies ${replies - startReplies}" else ""
            delay(500)
        }
        val gpu = s.gpuMsPerFrame.let { if (it < 0) "n/a" else "%.1f ms".format(it) }
        log(
            "result over %.0f s: avg %.1f fps (lowest second %d, highest %d), %d frames, slow (>34 ms) %d, worst gap %.1f ms, skipped by GPU %d, CPU %.2f ms/frame, GPU %s%s"
                .format(s.seconds, s.averageFps, s.lowestFps, s.highestFps, s.drawn, s.slow, s.worstGapMs, s.skipped, s.cpuMsPerFrame, gpu, if (r.talk) ", replies ${replies - startReplies}" else ""),
        )
        stopTalking()
        log("after: ${Memory.now()} · battery ${batteryC()} °C")
        line = "Finished. 3D still running."
        running = false
    }

    /** The brain writes replies back to back on its own thread (not shown, not logged), as hard as it can work. */
    private fun startTalking() {
        if (!PetModelHost.loaded) return
        val prompt = PetPrompt.load(context)
        val time = PetBrain.timeOfDay(15)
        val input = PetBrain.input("Mochi", "bunny", "kid", 35, 70, 80, 60, time, 5, "both", "Sunny", "Kiwi", "played", "you", listOf("opened_app", "fed"), null)
        val text = PetBrain.prompt(prompt.system, input)
        val grammar = PetRules.grammar(prompt.grammar, PetRules.allowed("played", time, 35, 70, 80, 60))
        talking = true
        talker = Thread({
            while (talking) {
                PetModelHost.resume()
                if (PetModelHost.generate(text, grammar, Random.nextInt()) != null) replies++
            }
        }, "mochi3d-talk").apply { isDaemon = true; start() }
    }

    fun stopTalking() {
        if (!talking) return
        talking = false
        PetModelHost.cancel()
        talker?.join(10_000)
        talker = null
    }

    fun close() {
        stopTalking()
        // The brain stays loaded for the usual minute after this screen lets go, as on Mochi's screen.
        if (holding) PetModelHost.close()
        holding = false
    }
}

@Composable
internal fun Mochi3DTestScreen(start: Mochi3DRun?, onBack: () -> Unit) {
    val context = LocalContext.current
    val bench = remember { Bench(context) }
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose {
            view.keepScreenOn = false
            bench.close()
        }
    }
    LaunchedEffect(Unit) { if (start?.auto == true) job = scope.launch { bench.run(start) } }

    Column(Modifier.fillMaxSize().background(Color(0xFF1A1426)).safeDrawingPadding()) {
        Text("Mochi 3D (Filament) · ${bench.line}", color = Ink, fontSize = 13.sp, modifier = Modifier.padding(8.dp))
        Box(Modifier.fillMaxWidth().height(360.dp)) {
            // Stripes behind her: if the 3D view weren't transparent they'd be hidden.
            Canvas(Modifier.fillMaxSize()) {
                val step = 28.dp.toPx()
                var x = -size.height
                var i = 0
                while (x < size.width) {
                    drawLine(if (i++ % 2 == 0) Color(0xFFF6C9D6) else Color(0xFFB9E3DF), Offset(x, size.height), Offset(x + size.height, 0f), strokeWidth = step / 2)
                    x += step
                }
            }
            if (bench.show3d) Mochi3D(bench.mochi, Modifier.fillMaxSize())
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().padding(8.dp)) {
            for ((label, run) in listOf(
                "no brain" to Mochi3DRun(brain = false, talk = false, seconds = 60, auto = false),
                "brain loaded" to Mochi3DRun(brain = true, talk = false, seconds = 60, auto = false),
                "brain talking" to Mochi3DRun(brain = true, talk = true, seconds = 60, auto = false),
            )) {
                Button(
                    onClick = { if (!bench.running) job = scope.launch { bench.run(run) } },
                    colors = ButtonDefaults.buttonColors(containerColor = Panel, contentColor = Ink),
                    modifier = Modifier.weight(1f),
                ) { Text(label, fontSize = 11.sp, maxLines = 1) }
            }
            Button(
                onClick = {
                    job?.cancel()
                    onBack()
                },
                colors = ButtonDefaults.buttonColors(containerColor = Panel, contentColor = Ink),
            ) { Text("back", fontSize = 11.sp) }
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(8.dp)) {
            for (r in bench.results) Text(r, color = Ink, fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(bottom = 6.dp))
        }
    }
}
