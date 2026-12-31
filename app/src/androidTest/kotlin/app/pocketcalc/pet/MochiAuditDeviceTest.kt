package app.pocketcalc.pet

import android.net.ConnectivityManager
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import android.provider.Settings
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.random.Random
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Audit run on a test phone: the pinned voice (PetModelFile.candidate, the way PetModelHost loads it first), timed
 * the way Mochi's screen shows words (first checked sentence, then the whole line), plus the chat-tone classifier.
 * Needs a voice build (-PmochiVoiceSha256) with the voice already unpacked. Numbers come back as instrumentation
 * status lines, never through logcat; no words are reported. All names are invented.
 */
@RunWith(AndroidJUnit4::class)
class MochiAuditDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun report(key: String, value: Any?) = instrumentation.sendStatus(0, Bundle().apply { putString(key, value.toString()) })

    @Test
    fun voiceAndTone() {
        val args = InstrumentationRegistry.getArguments()
        val replies = args.getString("replies")?.toInt() ?: 10
        val airplane = Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        val network = context.getSystemService(ConnectivityManager::class.java).activeNetwork
        report("offline", "airplane=$airplane active_network=${network != null}")

        var t = SystemClock.elapsedRealtime()
        val tone = LocalTone.load { context.assets.open(LocalTone.ASSET) }
        report("tone_load_ms", SystemClock.elapsedRealtime() - t)
        t = SystemClock.elapsedRealtime()
        val (label, _) = tone.predict("a: Exam tomorrow and I know nothing b: You studied so much a: I'm so stressed b: I believe in you")
        report("tone_predict_ms", "${SystemClock.elapsedRealtime() - t} ($label)")

        t = SystemClock.elapsedRealtime()
        val file = PetModelFile.candidate(context)
        assertNotNull("no pinned voice: install a -PmochiVoiceSha256 build and open Mochi once", file)
        report("candidate_ms", SystemClock.elapsedRealtime() - t)
        report("candidate", "${file!!.name} ${file.length()} B, stamp ${File(file.parentFile, file.name + ".ok").readText().substringBefore(':').take(12)}…")

        val prompt = PetPrompt.load(context)
        report("pss_before_mb", Debug.getPss() / 1024)
        t = SystemClock.elapsedRealtime()
        val model = PetModel.load(context, file, prompt.sampling)
        assertNotNull("voice didn't load", model)
        report("load_ms", SystemClock.elapsedRealtime() - t)
        report("pss_loaded_mb", Debug.getPss() / 1024)
        report("threads", "${PetModel.threads} write, ${PetModel.PROMPT_THREADS} read")

        val cases = listOf(
            Triple("hugged", "partner", "tense"), Triple("fed", "you", null), Triple("opened_app", "you", "low"),
            Triple("played", "you", "cheerful"), Triple("petted", "partner", null), Triple("chat_tense", "none", "tense"),
            Triple("tickled", "you", null), Triple("message_received", "partner", "loving"), Triple("level_up", "none", null),
            Triple("poked", "you", "tense"),
        )
        val firsts = ArrayList<Long>()
        val wholes = ArrayList<Long>()
        var inTime = 0
        for (i in 0 until replies) {
            val (type, by, chat) = cases[i % cases.size]
            val time = PetBrain.timeOfDay(19)
            val input = PetBrain.input("Mochi", "bunny", "kid", 30, 70, 70, 60, time, 4, "both", "Sunny", "Kiwi", type, by,
                listOf("opened_app"), """{"days":12}""", chat)
            val grammar = PetRules.grammar(prompt.grammar, PetRules.allowed(type, time, 30, 70, 70, 60, chat))
            val started = SystemClock.elapsedRealtime()
            var firstToken = -1L
            var firstSentence = -1L
            val raw = model!!.generateStreaming(PetBrain.prompt(prompt.system, input), grammar, Random.nextInt()) { soFar ->
                val now = SystemClock.elapsedRealtime() - started
                if (firstToken < 0 && soFar.isNotEmpty()) firstToken = now
                if (firstSentence < 0) PetText.say(soFar)?.let { (words, done) -> if (PetText.ready(words, done).isNotEmpty()) firstSentence = now }
                true
            }
            val whole = SystemClock.elapsedRealtime() - started
            val s = model.lastStats()
            if (i > 0) {   // the first reply also reads the system prompt
                firsts += firstSentence
                wholes += whole
                if (firstSentence in 0..PetTalk.WORDS_WITHIN_MS) inTime++
            }
            report("reply_$i", "$type chat=$chat first_token=$firstToken ms first_sentence=$firstSentence ms whole=$whole ms " +
                "prompt=${s?.promptTokens} tok %.0f tok/s reply=${s?.replyTokens} tok %.1f tok/s json=${PetBrain.parse(raw ?: "") != null}"
                    .format(s?.promptPerSecond ?: 0.0, s?.replyPerSecond ?: 0.0))
        }
        report("pss_running_mb", Debug.getPss() / 1024)
        report("peak_rss_mb", File("/proc/self/status").readLines().first { it.startsWith("VmHWM:") }.filter { it.isDigit() }.toLong() / 1024)
        if (firsts.isNotEmpty()) report("summary", "first sentence avg ${firsts.average().toLong()} ms (max ${firsts.max()}), whole avg ${wholes.average().toLong()} ms, " +
            "first sentence within ${PetTalk.WORDS_WITHIN_MS} ms: $inTime/${firsts.size}")
        model!!.close()
    }
}
