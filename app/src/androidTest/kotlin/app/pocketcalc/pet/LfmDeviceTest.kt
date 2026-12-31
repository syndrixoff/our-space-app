package app.pocketcalc.pet

import android.app.ActivityManager
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * An untuned LFM model as Mochi's brain, on a real phone: load time, time to the first words, memory, and what she says.
 * Arguments: model=OMNI|SMALL, backend=GPU|CPU. Results come back as status lines, never through logcat. All names are invented.
 */
@RunWith(AndroidJUnit4::class)
class LfmDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val zone = ZoneId.systemDefault()

    private fun say(key: String, value: Any) = instrumentation.sendStatus(0, Bundle().apply { putString(key, value.toString()) })

    private fun memory(): String {
        val free = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.availMem
        val own = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        return "app ${own.totalPss / 1024} MB (graphics ${own.getMemoryStat("summary.graphics").toInt() / 1024} MB), phone free ${free / 1_000_000} MB"
    }

    @Test
    fun aDayOfWords() {
        val args = InstrumentationRegistry.getArguments()
        val which = Lfm.valueOf(args.getString("model") ?: "SMALL")
        val backend = args.getString("backend") ?: "GPU"
        assumeTrue("push ${which.file} into the app's files folder first", LfmFile.has(context))
        var t = SystemClock.elapsedRealtime()
        val file = LfmFile.ready(context, which)
        assertNotNull("not the pinned file, or no room", file)
        say("file", "${SystemClock.elapsedRealtime() - t} ms to copy and check")
        say("before", memory())
        t = SystemClock.elapsedRealtime()
        val model = LfmModel.load(context, file!!, which, listOf(backend))
        assertNotNull("$which didn't load on $backend", model)
        say("load", "$which on ${model!!.backend}: ${SystemClock.elapsedRealtime() - t} ms")
        say("loaded", memory())

        var now = 0L
        val speaker = PetSpeaker(PetPrompt.load(context), zone, { now }, timeoutMs = 15_000)
        val today = LocalDate.now(zone)
        fun state(hunger: Int, energy: Int) = PetState(
            name = "Mochi", species = Species.BUNNY, bornAt = today.minusDays(20).atStartOfDay(zone).toInstant().toEpochMilli(),
            hunger = hunger, happiness = 75, energy = energy, bond = 60, careDays = 18, streak = 7, caredToday = true,
            partnerCaredToday = true, xp = 200,
        )
        data class Moment(val hour: Int, val type: String, val by: String, val hunger: Int = 35, val energy: Int = 75, val chat: String? = null)
        val day = listOf(
            Moment(8, "good_morning", "you"), Moment(8, "fed", "you"), Moment(9, "message_received", "partner"),
            Moment(9, "hugged", "partner"), Moment(12, "petted", "you"), Moment(13, "played", "you"), Moment(13, "poked", "you"),
            Moment(13, "tickled", "you"), Moment(14, "bathed", "partner"), Moment(15, "hungry", "none", hunger = 92),
            Moment(15, "fed", "partner"), Moment(16, "message_sent", "you"), Moment(17, "location_shared", "partner"),
            Moment(18, "both_online", "none"), Moment(18, "streak_milestone", "none"), Moment(19, "chat_tense", "none", chat = "tense"),
            Moment(20, "made_up", "none"), Moment(21, "sleepy", "none", energy = 12), Moment(22, "goodnight", "you", energy = 30),
            Moment(9, "long_absence", "you"),
        )
        val firsts = ArrayList<Long>()
        val totals = ArrayList<Long>()
        val sources = HashMap<Source, Int>()
        for ((i, m) in day.withIndex()) {
            now = today.atTime(m.hour, i).atZone(zone).toInstant().toEpochMilli()
            val began = SystemClock.elapsedRealtime()
            var shownAt = 0L
            val spoken = speaker.speak(Heard(m.type, m.by, now, state(m.hunger, m.energy), Names("Sunny", "Kiwi"), "both", m.chat), model, null) {
                if (shownAt == 0L) shownAt = SystemClock.elapsedRealtime() - began
            }
            val total = SystemClock.elapsedRealtime() - began
            sources.merge(spoken.source, 1, Int::plus)
            if (spoken.source == Source.MODEL || spoken.source == Source.RETRIED) { firsts += shownAt; totals += total }
            say("line%02d".format(i + 1), "${m.type}/${m.by} [${spoken.source}${spoken.rejected}] first token ${model.lastFirstMs}, shown $shownAt, done $total ms: ${spoken.reply?.say}")
        }
        say("sources", sources)
        say("shown", "median ${firsts.sorted().getOrNull(firsts.size / 2)} ms, slowest ${firsts.maxOrNull()} ms")
        say("done", "median ${totals.sorted().getOrNull(totals.size / 2)} ms, slowest ${totals.maxOrNull()} ms")
        say("after", memory())
        model.close()
    }
}
