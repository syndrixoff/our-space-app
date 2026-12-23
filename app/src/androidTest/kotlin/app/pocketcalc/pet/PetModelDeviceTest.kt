package app.pocketcalc.pet

import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.random.Random

/**
 * Runs the real model on a real phone. Needs the model pushed first (tools/push_pet_model.ps1 -Debug).
 * Results come back as instrumentation status lines, never through logcat. Names here are made up.
 */
@RunWith(AndroidJUnit4::class)
class PetModelDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun report(key: String, value: Any?) = instrumentation.sendStatus(0, Bundle().apply { putString(key, value.toString()) })

    @Test
    fun oneReply() {
        var t = SystemClock.elapsedRealtime()
        val file = PetModelFile.ready(context)
        assertNotNull("model not on the phone: run tools/push_pet_model.ps1 -Debug", file)
        report("verify_ms", SystemClock.elapsedRealtime() - t)

        val prompt = PetPrompt.load(context)
        t = SystemClock.elapsedRealtime()
        val model = PetModel.load(context, file!!, prompt.sampling)
        assertNotNull("model didn't load", model)
        report("load_ms", SystemClock.elapsedRealtime() - t)
        report("threads", PetModel.THREADS)
        report("system_info", Llama.systemInfo())

        val time = PetBrain.timeOfDay(20)
        val input = PetBrain.input(
            "Mochi", "bunny", "baby", hunger = 30, happiness = 70, energy = 80, bond = 40, time = time, streak = 3,
            online = "both", you = "Sunny", partner = "Kiwi", eventType = "hugged", eventBy = "partner",
            recent = listOf("fed"), memory = null,
        )
        val grammar = PetRules.grammar(prompt.grammar, PetRules.allowed("hugged", time, 30, 70, 80, 40))
        repeat(2) { i ->
            t = SystemClock.elapsedRealtime()
            val raw = model!!.generate(PetBrain.prompt(prompt.system, input), grammar, Random.nextInt())
            report("reply_${i}_ms", SystemClock.elapsedRealtime() - t)
            report("reply_$i", raw)
            assertNotNull("no reply", PetBrain.parse(raw ?: ""))
        }
        model!!.close()
    }

    /**
     * Five replies at one thread count (-e threads N), with the system prompt already cached, as in the app after
     * its first reply. Run once per thread count in a fresh process, resting the phone in between.
     */
    @Test
    fun timing() {
        val threads = InstrumentationRegistry.getArguments().getString("threads")?.toInt() ?: PetModel.THREADS
        val count = InstrumentationRegistry.getArguments().getString("replies")?.toInt() ?: CASES.size
        var t = SystemClock.elapsedRealtime()
        val file = PetModelFile.ready(context)
        assertNotNull("model not on the phone: run tools/push_pet_model.ps1 -Debug", file)
        report("verify_ms", SystemClock.elapsedRealtime() - t)
        val prompt = PetPrompt.load(context)
        report("ram_before_mb", pssMb())

        t = SystemClock.elapsedRealtime()
        val model = PetModel.load(context, file!!, prompt.sampling, threads)
        assertNotNull("model didn't load", model)
        report("load_ms", SystemClock.elapsedRealtime() - t)
        report("ram_loaded_mb", pssMb())
        report("threads", threads)

        // The first reply after the screen opens also reads the system prompt; it isn't one of the five.
        val cases = CASES.take(count).map { it.build(prompt) }
        t = SystemClock.elapsedRealtime()
        model!!.generate(cases[0].first, cases[0].second, Random.nextInt())
        report("warmup", "${SystemClock.elapsedRealtime() - t} ms, ${model.lastStats()?.promptTokens} prompt tokens")

        val totals = ArrayList<Long>()
        val promptSpeeds = ArrayList<Double>()
        val replySpeeds = ArrayList<Double>()
        cases.forEachIndexed { i, (text, grammar) ->
            t = SystemClock.elapsedRealtime()
            val raw = model.generate(text, grammar, Random.nextInt())
            val ms = SystemClock.elapsedRealtime() - t
            val s = model.lastStats()!!
            assertTrue("system prompt wasn't cached", s.cached)
            assertNotNull("no reply", PetBrain.parse(raw ?: ""))
            totals += ms
            promptSpeeds += s.promptPerSecond
            replySpeeds += s.replyPerSecond
            val speeds = "prompt ${s.promptTokens} tok %.0f tok/s | reply ${s.replyTokens} tok %.1f tok/s".format(s.promptPerSecond, s.replyPerSecond)
            report("reply_$i", "$ms ms | $speeds | ${CASES[i].type}/${CASES[i].by} | $raw")
        }
        report("ram_running_mb", pssMb())
        report("ram_peak_rss_mb", peakRssMb())
        report(
            "summary",
            "threads=$threads avg=${totals.average().toLong()} ms slowest=${totals.max()} ms " +
                "prompt=%.0f tok/s reply=%.1f tok/s".format(promptSpeeds.average(), replySpeeds.average()),
        )
        model.close()
    }

    private fun pssMb() = Debug.getPss() / 1024

    /** The most this process has ever held in RAM (VmHWM), model pages included. */
    private fun peakRssMb() = File("/proc/self/status").readLines().first { it.startsWith("VmHWM:") }
        .filter { it.isDigit() }.toLong() / 1024

    /** One made-up moment for the timing test. Names are invented. */
    private data class Case(
        val type: String, val by: String, val hour: Int, val hunger: Int, val happiness: Int, val energy: Int,
        val bond: Int, val streak: Int, val memory: String?,
    ) {
        fun build(p: PetPrompt): Pair<String, String> {
            val time = PetBrain.timeOfDay(hour)
            val input = PetBrain.input(
                "Mochi", "bunny", "kid", hunger, happiness, energy, bond, time, streak, "both", "Sunny", "Kiwi",
                type, by, listOf("opened_app", "fed"), memory,
            )
            return PetBrain.prompt(p.system, input) to PetRules.grammar(p.grammar, PetRules.allowed(type, time, hunger, happiness, energy, bond))
        }
    }

    private companion object {
        val CASES = listOf(
            Case("hugged", "partner", 20, 30, 75, 70, 60, 5, """{"days":12,"traits":["loves_hugs"],"fav_partner":"hugged","now":"usual","likes":["mango"]}"""),
            Case("fed", "you", 8, 70, 60, 85, 55, 5, """{"days":12,"now":"usual"}"""),
            Case("played", "you", 15, 35, 70, 80, 55, 5, """{"days":12,"traits":["playful"],"yesterday":"played"}"""),
            Case("poked", "you", 19, 25, 80, 75, 60, 5, null),
            Case("opened_app", "you", 22, 40, 65, 50, 60, 5, """{"days":12,"traits":["loves_hugs","night_owls"],"likes":["mango","rain"]}"""),
        )
    }
}
