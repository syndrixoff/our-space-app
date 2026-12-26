package app.pocketcalc

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketcalc.pet.Heard
import app.pocketcalc.pet.ModelLoad
import app.pocketcalc.pet.Names
import app.pocketcalc.pet.PetBrain
import app.pocketcalc.pet.PetMemory
import app.pocketcalc.pet.PetModel
import app.pocketcalc.pet.PetModelFile
import app.pocketcalc.pet.PetPrompt
import app.pocketcalc.pet.PetRules
import app.pocketcalc.pet.PetSpeaker
import app.pocketcalc.pet.PetState
import app.pocketcalc.pet.Species
import java.time.LocalDate
import java.time.ZoneId
import kotlin.random.Random
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * Debug builds only: times the pet's model on this phone, in the foreground with the screen on, no adb needed.
 * Warm-up then 3 replies at 2 and 4 threads, memory-mapped and then fully in RAM; a run with no new step or token for
 * 20 s is marked STALLED with the exact step and skipped. Then 20 replies with the fastest setting that didn't stall.
 * Results are shown on screen only, never logged. Every name is made up.
 */

private val Ink = Color(0xFFF7F0FB)
private val Dim = Color(0xFFBBADCC)
private val Bad = Color(0xFFFF6B9A)
private val Good = Color(0xFF7FD6CE)
private const val STALL_MS = 20_000L

/** One setting's results. */
private class Run(val threads: Int, val mode: ModelLoad) {
    val name = "$threads threads, " + if (mode == ModelLoad.MAPPED) "mmap" else "in RAM"
    var loadMs = -1L
    var warmupMs = -1L
    val times = ArrayList<Long>()
    val promptSpeeds = ArrayList<Double>()
    val replySpeeds = ArrayList<Double>()
    var freeRamMb = -1L
    var pssMb = -1L
    var stall: String? = null
    val finished get() = stall == null && times.size == 3
}

/** Work on its own thread, so a stuck model can be left behind without blocking anything else. */
private class Background<T>(work: () -> T) {
    val started = SystemClock.elapsedRealtime()
    @Volatile var done = false
    @Volatile var value: T? = null
    @Volatile var error: Throwable? = null

    init {
        Thread({
            try {
                value = work()
            } catch (t: Throwable) {
                error = t
            } finally {
                done = true
            }
        }, "speed-test").apply { isDaemon = true }.start()
    }
}

private class SpeedTest(private val context: Context) {
    var live by mutableStateOf("Not started")
    var running by mutableStateOf(false)
    var finished by mutableStateOf(false)
    val runs = mutableStateListOf<Run>()
    var best by mutableStateOf<String?>(null)
    val replies = mutableStateListOf<String>()
    var freeRamAtEnd by mutableStateOf(-1L)
    /** Bumped whenever a run's numbers change inside it, so the summary redraws. */
    var revision by mutableStateOf(0)

    private fun now() = SystemClock.elapsedRealtime()
    private fun freeRamMb(): Long = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.availMem / (1024 * 1024)

    /** Waits for [job] while showing progress; null if it stalled (then [onStall] gets the exact step). */
    private suspend fun <T> watch(job: Background<T>, model: PetModel?, what: String, onStall: (String) -> Unit): T? {
        var lastSign = Long.MIN_VALUE
        var lastChange = now()
        while (!job.done) {
            delay(200)
            val p = model?.progress()
            val sign = p?.let { it.step.ordinal * 1_000_000L + it.tokens } ?: -1L
            if (sign != lastSign) {
                lastSign = sign
                lastChange = now()
            }
            val seconds = (now() - job.started) / 1000.0
            live = "$what\n${p?.step?.title ?: "working"} · token ${p?.tokens ?: 0} · ${"%.1f".format(seconds)} s"
            if (now() - lastChange > STALL_MS) {
                val detail = "$what: no new step or token for 20 s while ${p?.step?.title ?: "loading"} (token ${p?.tokens ?: 0}); " +
                    "last sign of life ${(p?.quietMs ?: 0) / 1000} s before"
                model?.cancel()
                var waited = 0
                while (!job.done && waited < 3_000) {
                    delay(100)
                    waited += 100
                }
                onStall(detail + if (job.done) "; it stopped when asked." else "; it didn't stop when asked (left behind).")
                return null
            }
        }
        job.error?.let { onStall("$what: failed (${it.javaClass.simpleName})"); return null }
        return job.value
    }

    suspend fun start() {
        running = true
        finished = false
        runs.clear()
        replies.clear()
        best = null
        live = "Checking the model file…"
        val fileJob = Background { PetModelFile.ready(context) }
        while (!fileJob.done) delay(100)
        val file = fileJob.value
        if (file == null) {
            live = "No model on this phone. Push it with tools/push_pet_model.ps1 -Debug, then try again."
            running = false
            return
        }
        val prompt = PetPrompt.load(context)
        val cases = CASES.map { it.build(prompt) }

        for ((threads, mode) in listOf(2 to ModelLoad.MAPPED, 4 to ModelLoad.MAPPED, 2 to ModelLoad.IN_RAM, 4 to ModelLoad.IN_RAM)) {
            val run = Run(threads, mode)
            runs += run
            live = "${run.name}: loading"
            val loading = Background { PetModel.load(context, file, prompt.sampling, threads, mode) }
            val model = watch(loading, null, "${run.name}: loading") { run.stall = it }
            if (model == null) {
                if (run.stall == null) run.stall = "${run.name}: the model didn't load"
                revision++
                continue
            }
            run.loadMs = now() - loading.started
            run.freeRamMb = freeRamMb()
            run.pssMb = Debug.getPss() / 1024
            var leftBehind = false
            for (i in 0..3) {
                val what = "${run.name} · " + if (i == 0) "warm-up" else "reply $i of 3"
                val (text, grammar) = cases[i % cases.size]
                model.resume()
                val job = Background {
                    val t = SystemClock.elapsedRealtime()
                    model.generate(text, grammar, Random.nextInt())
                    SystemClock.elapsedRealtime() - t
                }
                val ms = watch(job, model, what) { run.stall = it }
                if (ms == null) {
                    leftBehind = !job.done
                    break
                }
                val stats = model.lastStats()
                if (i == 0) run.warmupMs = ms else {
                    run.times += ms
                    stats?.let {
                        run.promptSpeeds += it.promptPerSecond
                        run.replySpeeds += it.replyPerSecond
                    }
                }
                revision++
            }
            // A model still stuck in a reply can't be freed safely: it's left as it is.
            if (!leftBehind) model.close()
            revision++
            live = "${run.name}: done. Resting 3 s"
            delay(3_000)
        }

        val fastest = runs.filter { it.finished }.minByOrNull { it.times.average() }
        if (fastest == null) {
            best = "Every setting stalled or failed: no 20 replies."
        } else {
            best = "Fastest without a stall: ${fastest.name}"
            twentyReplies(file, prompt, fastest)
        }
        freeRamAtEnd = freeRamMb()
        live = "Finished"
        running = false
        finished = true
    }

    private suspend fun twentyReplies(file: java.io.File, prompt: PetPrompt, setting: Run) {
        live = "20 replies at ${setting.name}: loading"
        val loading = Background { PetModel.load(context, file, prompt.sampling, setting.threads, setting.mode) }
        val model = watch(loading, null, "20 replies: loading") { replies += "STALLED $it" } ?: return
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        fun at(daysAgo: Long, hour: Int, minute: Int = 0) = today.minusDays(daysAgo).atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()
        val memory = PetMemory(object : PetMemory.Store {
            var text: String? = null
            override fun load() = text
            override fun save(text: String) { this.text = text }
        }, zone)
        for (d in 14L downTo 1L) {
            memory.log("fed", "you", at(d, 8))
            memory.log("played", "you", at(d, 18))
            memory.log("hugged", "partner", at(d, 21))
            memory.log("message_received", "partner", at(d, 13))
        }
        memory.teach("mango")
        var clock = 0L
        // The app's timeout is a placeholder until these numbers are in: 30 s here so every reply can finish.
        val speaker = PetSpeaker(prompt, zone, { clock }, timeoutMs = 30_000)
        var stopped = false
        for ((i, m) in MOMENTS.withIndex()) {
            clock = at(0, m.hour, m.minute)
            val state = PetState(
                name = "Mochi", species = Species.BUNNY, bornAt = at(20, 9), hunger = 100 - m.full, happiness = m.happy,
                energy = m.energy, bond = 60, careDays = 18, streak = m.streak, caredToday = true, partnerCaredToday = true, xp = 200,
            )
            val heard = Heard(m.type, m.by, clock, state, m.names, "both")
            val job = Background { SystemClock.elapsedRealtime().let { t -> speaker.speak(heard, model, memory) to SystemClock.elapsedRealtime() - t } }
            val done = watch(job, model, "20 replies at ${setting.name} · reply ${i + 1} of 20") { replies += "%02d STALLED: %s".format(i + 1, it) }
            if (done == null) {
                stopped = true
                break
            }
            val (spoken, ms) = done
            val r = spoken.reply
            replies += "%02d %02d:%02d %s/%s · full %d energy %d · %s%s · %d ms\n    %s".format(
                i + 1, m.hour, m.minute, m.type, m.by, m.full, m.energy,
                spoken.source.name.lowercase(), if (spoken.rejected.isEmpty()) "" else spoken.rejected.joinToString(",", " (", ")") { it.name.lowercase() }, ms,
                r?.let { "${it.say} ${it.emote}".trim() + " [${it.mood}/${it.anim}]" } ?: "(nothing fits: stays quiet)",
            )
        }
        if (!stopped && !PetSpeaker.modelStalled) model.close()
    }

    private class Case(val type: String, val by: String, val hour: Int, val hunger: Int, val energy: Int, val memory: String?) {
        fun build(p: PetPrompt): Pair<String, String> {
            val time = PetBrain.timeOfDay(hour)
            val input = PetBrain.input("Mochi", "bunny", "kid", hunger, 70, energy, 60, time, 5, "both", "Sunny", "Kiwi", type, by, listOf("opened_app", "fed"), memory)
            return PetBrain.prompt(p.system, input) to PetRules.grammar(p.grammar, PetRules.allowed(type, time, hunger, 70, energy, 60))
        }
    }

    private class Moment(
        val hour: Int, val minute: Int, val type: String, val by: String,
        val full: Int = 65, val energy: Int = 75, val happy: Int = 70, val streak: Int = 6, val names: Names = Names("Sunny", "Kiwi"),
    )

    private companion object {
        val CASES = listOf(
            Case("hugged", "partner", 20, 30, 70, """{"days":12,"traits":["loves_hugs"],"fav_partner":"hugged","now":"usual","likes":["mango"]}"""),
            Case("fed", "you", 8, 70, 85, """{"days":12,"now":"usual"}"""),
            Case("played", "you", 15, 35, 80, """{"days":12,"traits":["playful"],"yesterday":"played"}"""),
            Case("poked", "you", 19, 25, 75, null),
        )
        val MOMENTS = listOf(
            Moment(7, 30, "opened_app", "you", full = 45, energy = 90),
            Moment(7, 32, "good_morning", "you", full = 45, energy = 90),
            Moment(7, 40, "fed", "you", full = 80, energy = 90),
            Moment(9, 15, "message_received", "partner", names = Names("Sunny", "Zoë")),
            Moment(9, 20, "hugged", "partner"),
            Moment(12, 30, "petted", "you", full = 55),
            Moment(13, 0, "played", "you", full = 50, energy = 60),
            Moment(13, 1, "poked", "you", full = 50, energy = 58),
            Moment(13, 2, "tickled", "you", full = 50, energy = 57, names = Names(null, null)),
            Moment(15, 30, "hungry", "none", full = 8, happy = 50),
            Moment(15, 45, "fed", "partner", full = 43),
            Moment(17, 10, "location_shared", "partner", names = Names(null, null)),
            Moment(18, 0, "partner_came_online", "partner"),
            Moment(18, 1, "both_online", "none"),
            Moment(18, 30, "streak_milestone", "none", streak = 7),
            Moment(19, 0, "level_up", "none", happy = 85),
            Moment(20, 30, "played", "you", energy = 15, full = 60),
            Moment(21, 30, "sleepy", "none", energy = 12),
            Moment(22, 45, "goodnight", "partner", energy = 30),
            Moment(23, 10, "sos_received", "partner"),
        )
    }
}

/** The speed test screen. Keeps the screen on while open. Results on screen only. */
@Composable
fun SpeedTestScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val test = remember { SpeedTest(context.applicationContext) }
    var showingReplies by remember { mutableStateOf(false) }
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    Column(Modifier.fillMaxSize().background(Color(0xFF1A1426)).safeDrawingPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LabButton("Back", enabled = !test.running) { onBack() }
            LabButton(if (test.finished) "Run again" else "Run", enabled = !test.running) { scope.launch { test.start() } }
            LabButton(if (showingReplies) "Summary" else "20 replies", enabled = test.finished) { showingReplies = !showingReplies }
        }
        Text(test.live, color = Ink, fontSize = 14.sp, fontFamily = FontFamily.Monospace)
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!showingReplies) Summary(test) else for (line in test.replies) Text(line, color = Ink, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
        }
    }
}

@Composable
private fun Summary(test: SpeedTest) {
    if (test.revision < 0) return   // reading it redraws the summary as runs fill in
    Text("Speed test · ${Build.MANUFACTURER} ${Build.MODEL}" + (if (Build.VERSION.SDK_INT >= 31) " · ${Build.SOC_MODEL}" else ""), color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    Text("Warm-up, then 3 replies per setting. Stalled = no new step or token for 20 s.", color = Dim, fontSize = 12.sp)
    for (run in test.runs) {
        val avg = if (run.times.isEmpty()) "-" else "${run.times.average().toLong()} ms"
        val slowest = run.times.maxOrNull()?.let { "$it ms" } ?: "-"
        val prompt = if (run.promptSpeeds.isEmpty()) "-" else "%.0f tok/s".format(run.promptSpeeds.average())
        val reply = if (run.replySpeeds.isEmpty()) "-" else "%.1f tok/s".format(run.replySpeeds.average())
        Text(run.name, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Text(
            "avg $avg · slowest $slowest · prompt $prompt · reply $reply\n" +
                "load ${if (run.loadMs < 0) "-" else "${run.loadMs} ms"} · warm-up ${if (run.warmupMs < 0) "-" else "${run.warmupMs} ms"} · " +
                "free RAM ${run.freeRamMb} MB · app ${run.pssMb} MB",
            color = Dim, fontSize = 12.sp, fontFamily = FontFamily.Monospace,
        )
        run.stall?.let { Text("STALLED · $it", color = Bad, fontSize = 12.sp) } ?: if (run.finished) Text("OK", color = Good, fontSize = 12.sp) else Unit
    }
    test.best?.let { Text(it, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold) }
    if (test.finished) {
        val stalls = test.runs.count { it.stall != null } + test.replies.count { "STALLED" in it }
        Text("Stalls: $stalls · free RAM at the end ${test.freeRamAtEnd} MB" + if (PetSpeaker.modelStalled) " · model now off until restart" else "", color = Ink, fontSize = 13.sp)
    }
}

@Composable
private fun LabButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF241B33), contentColor = Ink)) {
        Text(text, fontSize = 12.sp)
    }
}
