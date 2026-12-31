package app.pocketcalc

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.pocketcalc.pet.BunnyMotion
import app.pocketcalc.pet.By
import app.pocketcalc.pet.Heard
import app.pocketcalc.pet.Names
import app.pocketcalc.pet.PetCue
import app.pocketcalc.pet.PetModelHost
import app.pocketcalc.pet.PetPrompt
import app.pocketcalc.pet.PetState
import app.pocketcalc.pet.PetTalk
import app.pocketcalc.pet.RuleBrain
import app.pocketcalc.pet.Species
import app.pocketcalc.ui.Mochi3DState
import java.time.LocalTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/*
 * Debug builds only: Mochi's voice in Bunny lab, the same way her screen does it (PetTalk): her body reacts at once,
 * the words follow from the AI brain, or a built-in line after 7 s. A made-up pet and made-up names, no vault, no
 * memory. Timings go to logcat under "MochiVoice" (numbers and where the line came from, never the words).
 */
internal class LabVoice(private val context: Context) {
    var said by mutableStateOf("")
        private set
    var shown by mutableIntStateOf(0)
        private set
    var info by mutableStateOf("brain: not asked yet")
        private set
    var busy by mutableStateOf(false)
        private set
    private var talk: PetTalk? = null
    private val rules = RuleBrain()
    /** Words shown as they're written (PetScreen does this); off, the whole line must come within the 7 s. */
    var live = false

    private val state = PetState(
        name = "Mochi", species = Species.BUNNY, bornAt = System.currentTimeMillis() - 20 * 86_400_000L, hunger = 40,
        happiness = 70, energy = 75, bond = 60, careDays = 18, streak = 6, caredToday = true, partnerCaredToday = true, xp = 200,
    )

    fun open() = PetModelHost.open(context)

    fun close() {
        PetModelHost.close()
        talk?.close()
    }

    /** One event: the move at once, then the words. Returns ms from the event to her words. */
    suspend fun say(cue: PetCue, by: By, motion: BunnyMotion, mochi3d: Mochi3DState): Long {
        val voice = talk ?: withContext(Dispatchers.IO) { PetTalk(PetPrompt.load(context)) }.also { talk = it }
        busy = true
        val started = SystemClock.elapsedRealtime()
        val now = rules.react(state, cue, by, LocalTime.now().hour, emptyList())
        mochi3d.play(now.anim, motion)
        val heard = Heard(cue.id, by.id, System.currentTimeMillis(), state, Names("Sunny", "Kiwi"), "both")
        val turn = voice.next()
        var firstWords = -1L
        val onWords: ((String) -> Unit)? = if (live) { _ -> if (firstWords < 0) firstWords = SystemClock.elapsedRealtime() - started } else null
        val spoken = withContext(voice.dispatcher) { voice.line(heard, null, turn, onWords) }
        val whole = SystemClock.elapsedRealtime() - started
        val ms = if (firstWords >= 0) firstWords else whole
        info = "${cue.id}: ${spoken.source.name.lowercase()} line after $ms ms (brain ${if (PetModelHost.loaded) "loaded" else "not loaded"})"
        Log.i(TAG, "first words after $ms ms, ${spoken.source.name.lowercase()}, brain loaded ${PetModelHost.loaded}" + if (live) ", whole line after $whole ms, live" else "")
        val reply = spoken.reply
        if (reply != null) {
            said = if (reply.emote.isEmpty()) reply.say else "${reply.say} ${reply.emote}"
            shown = 0
            val typing = (said.length * 35).coerceAtMost(2_500)
            motion.talk(typing)
            while (shown < said.length) {
                delay(35)
                shown = (shown + (said.length * 35 / typing.coerceAtLeast(1)).coerceAtLeast(1)).coerceAtMost(said.length)
            }
        } else {
            said = "(stays quiet)"
            shown = said.length
        }
        busy = false
        return ms
    }

    /** Ten events in a row, as fast as she answers: time to each first word and the total. */
    suspend fun ten(motion: BunnyMotion, mochi3d: Mochi3DState) {
        val cues = listOf(
            PetCue.FED to By.YOU, PetCue.HUGGED to By.PARTNER, PetCue.POKED to By.YOU, PetCue.PLAYED to By.YOU,
            PetCue.MESSAGE_RECEIVED to By.PARTNER, PetCue.PETTED to By.YOU, PetCue.TICKLED to By.YOU,
            PetCue.GOOD_MORNING to By.YOU, PetCue.HUGGED to By.YOU, PetCue.FED to By.PARTNER,
        )
        val started = SystemClock.elapsedRealtime()
        val times = ArrayList<Long>()
        for ((cue, by) in cues) times += say(cue, by, motion, mochi3d)
        val total = SystemClock.elapsedRealtime() - started
        info = "10 replies: total $total ms, first words ${times.min()}..${times.max()} ms, average ${times.average().toLong()} ms"
        Log.i(TAG, "10 replies: total $total ms, first words min ${times.min()} max ${times.max()} avg ${times.average().toLong()} ms")
    }

    private companion object {
        const val TAG = "MochiVoice"
    }
}
