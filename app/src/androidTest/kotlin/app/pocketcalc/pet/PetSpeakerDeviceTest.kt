package app.pocketcalc.pet

import android.os.Bundle
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Twenty events through the real model and every check, one made-up day. Needs the model on the device.
 * Each result comes back as an instrumentation status line, never through logcat. All names are invented.
 */
@RunWith(AndroidJUnit4::class)
class PetSpeakerDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val zone = ZoneId.systemDefault()
    private val today = LocalDate.now(zone)
    private fun at(daysAgo: Long, hour: Int, minute: Int = 0) =
        today.minusDays(daysAgo).atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    private class InMemory : PetMemory.Store {
        var text: String? = null
        override fun load() = text
        override fun save(text: String) { this.text = text }
    }

    private data class Moment(
        val hour: Int, val minute: Int, val type: String, val by: String,
        val hunger: Int = 35, val happiness: Int = 70, val energy: Int = 75, val bond: Int = 60, val streak: Int = 6,
        val names: Names = Names("Sunny", "Kiwi"), val lateMinutes: Int = 0,
    )

    @Test
    fun twentyReplies() {
        val file = PetModelFile.ready(context)
        assertNotNull("model not on the device: run tools/push_pet_model.ps1 -Debug", file)
        val prompt = PetPrompt.load(context)
        val threads = InstrumentationRegistry.getArguments().getString("threads")?.toInt() ?: PetModel.THREADS
        val model = PetModel.load(context, file!!, prompt.sampling, threads)
        assertNotNull("model didn't load", model)
        instrumentation.sendStatus(0, Bundle().apply { putString("threads", threads.toString()) })

        // Two made-up weeks: breakfast, play after work, hugs at night. And one taught word.
        val memory = PetMemory(InMemory(), zone)
        for (d in 14L downTo 1L) {
            memory.log("fed", "you", at(d, 8))
            memory.log("played", "you", at(d, 18))
            memory.log("hugged", "partner", at(d, 21))
            memory.log("hugged", "you", at(d, 21, 5))
            memory.log("message_received", "partner", at(d, 13))
        }
        memory.teach("mango")

        var now = 0L
        val speaker = PetSpeaker(prompt, zone, { now })
        val moments = listOf(
            Moment(7, 30, "opened_app", "you", hunger = 55, energy = 90),
            Moment(7, 32, "good_morning", "you", hunger = 55, energy = 90),
            Moment(7, 40, "fed", "you", hunger = 20, energy = 90),
            Moment(9, 15, "message_received", "partner", names = Names("Sunny", "Zoë")),
            Moment(9, 20, "hugged", "partner", lateMinutes = 25),
            Moment(12, 30, "petted", "you", hunger = 45),
            Moment(13, 0, "played", "you", hunger = 50, energy = 60),
            Moment(13, 1, "poked", "you", hunger = 50, energy = 58),
            Moment(13, 2, "tickled", "you", hunger = 50, energy = 57, names = Names(null, null)),
            Moment(15, 30, "hungry", "none", hunger = 92, happiness = 50),
            Moment(15, 45, "fed", "partner", hunger = 57, lateMinutes = 5),
            Moment(17, 10, "location_shared", "partner", names = Names(null, null)),
            Moment(18, 0, "partner_came_online", "partner"),
            Moment(18, 1, "both_online", "none"),
            Moment(18, 30, "streak_milestone", "none", streak = 7),
            Moment(19, 0, "level_up", "none", happiness = 85),
            Moment(20, 30, "played", "you", energy = 15, hunger = 40),
            Moment(21, 30, "sleepy", "none", energy = 12),
            Moment(22, 45, "goodnight", "partner", energy = 30),
            Moment(23, 10, "sos_received", "partner", names = Names("Sunny", "Kiwi")),
        )
        moments.forEachIndexed { i, m ->
            now = at(0, m.hour, m.minute)
            val state = PetState(
                name = "Mochi", species = Species.BUNNY, bornAt = at(20, 9), hunger = m.hunger, happiness = m.happiness,
                energy = m.energy, bond = m.bond, careDays = 18, streak = m.streak, caredToday = true, partnerCaredToday = true,
                xp = 200,
            )
            val heard = Heard(m.type, m.by, now - m.lateMinutes * 60_000L, state, m.names, "both")
            val t = SystemClock.elapsedRealtime()
            val spoken = speaker.speak(heard, model, memory)
            val ms = SystemClock.elapsedRealtime() - t
            val r = spoken.reply
            val memoryBlock = spoken.input?.substringAfter("\"memory\":", "")?.removeSuffix("}")?.ifEmpty { null }
            instrumentation.sendStatus(0, Bundle().apply {
                putString(
                    "r%02d".format(i + 1),
                    listOf(
                        "%02d:%02d".format(m.hour, m.minute), m.type, m.by,
                        "full=${100 - m.hunger} energy=${m.energy} happy=${m.happiness} bond=${m.bond} streak=${m.streak}",
                        "names=${m.names.you ?: "-"}/${m.names.partner ?: "-"}",
                        spoken.source.name + if (spoken.rejected.isEmpty()) "" else spoken.rejected.joinToString(",", " (", ")"),
                        "${ms}ms",
                        r?.let { "${it.say} ${it.emote}".trim() + " [${it.mood}/${it.anim}]" } ?: "(silent)",
                        "memory=${memoryBlock ?: "-"}",
                    ).joinToString(" | "),
                )
            })
        }
        model!!.close()
    }
}
