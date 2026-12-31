package app.pocketcalc.pet

import app.pocketcalc.together.Insights
import app.pocketcalc.together.Insights.Feeling
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.random.Random
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Regression tests for defects found in the Mochi V2.3 audit (reports/mochi-v2.3-audit). Names here are made up. */
class MochiAuditRegressionTest {
    private val zone: ZoneId = ZoneOffset.ofHoursMinutes(5, 30)
    private fun at(day: Int, hour: Int, minute: Int = 0) = LocalDateTime.of(2026, 12, day, hour, minute).atZone(zone).toInstant().toEpochMilli()
    private val prompt = PetPrompt(JSONObject(File("src/main/assets/pet/pet_prompt.json").readText()))
    private var now = at(20, 15)

    @Before fun fresh() {
        PetSpeaker.modelStalled = false
        SosCalm.clear()
    }

    @After fun calm() = SosCalm.clear()

    private fun state() = PetState("Mochi", Species.BUNNY, at(1, 9), 30, 70, 70, 50, 5, 3, true, true)
    private fun heard(type: String = "chat_tense", by: String = "none", chat: String? = "tense") =
        Heard(type, by, now, state(), Names("Kavin", "Meera"), "both", chat)

    private fun reply(say: String) = """{"say":"$say","mood":"calm","anim":"nuzzle","emote":""}"""

    /** Writes each reply a character at a time, as the phone's model does, and stops when told. */
    private class Streaming(vararg replies: String) : PetGenerator {
        private val script = ArrayDeque(replies.toList())
        var calls = 0
        override fun generate(prompt: String, grammar: String, seed: Int): String? = script.removeFirstOrNull()
        override fun generateStreaming(prompt: String, grammar: String, seed: Int, soFar: (String) -> Boolean): String? {
            calls++
            val raw = script.removeFirstOrNull() ?: return null
            for (i in 1..raw.length) if (!soFar(raw.substring(0, i))) return null
            return raw
        }
        override fun cancel() = Unit
        override fun resume() = Unit
    }

    // Audit issue VOICE-1: with live words (how Mochi's screen always asks), a line she just said was shown again.

    @Test
    fun liveWordsDoNotRepeatTheLineSheJustSaid() {
        val speaker = PetSpeaker(prompt, zone, { now }, Random(1))
        val same = "I can listen. No need to answer me."
        val first = speaker.speak(heard(), Streaming(reply(same)), null, onWords = {})
        assertEquals(same, first.reply?.say)
        now += 60_000
        val shown = ArrayList<String>()
        val model = Streaming(reply(same), reply("Soft paws here. Take your time, Kavin."))
        val second = speaker.speak(heard("hugged", "you"), model, null, onWords = { shown += it })
        assertEquals(Source.RETRIED, second.source)
        assertEquals(listOf(Rejection.REPEAT), second.rejected)
        assertEquals("Soft paws here. Take your time, Kavin.", second.reply?.say)
        assertTrue("the repeated opening was never shown: $shown", shown.none { it.startsWith("I can listen") })
    }

    @Test
    fun liveWordsStillAllowAShortSharedOpening() {
        val speaker = PetSpeaker(prompt, zone, { now }, Random(1))
        speaker.speak(heard("hugged", "you", null), Streaming(reply("Kavin! You came back to me.")), null, onWords = {})
        now += 60_000
        val second = speaker.speak(heard("fed", "you", null), Streaming(reply("Kavin! Carrots are my favourite.")), null, onWords = {})
        assertEquals("a name alone is not a repeat", Source.MODEL, second.source)
    }

    // Audit issue VOICE-2: hedged hunger and sleep claims ("I'm a bit hungry") got past the state check.

    @Test
    fun hedgedHungerAndSleepClaimsAreCheckedToo() {
        // Lines the V2.3 voice wrote in the audit run, with the state they were written for.
        assertFalse(PetRules.fitsState("Late night, both online? Let's chat, then bed. I'm a bit hungry too.", "opened_app", "late_night", 10, 30))
        assertFalse(PetRules.fitsState("Your partner's first message! Vikram, open it! I'm a bit sleepy.", "message_received", "morning", 40, 55))
        assertFalse(PetRules.fitsState("My tummy is empty. Snack?", "played", "afternoon", 20, 80))
        // True claims, negations and the events that allow them still pass.
        assertTrue(PetRules.fitsState("I'm a bit hungry. Snack time?", "opened_app", "afternoon", 70, 80))
        assertTrue(PetRules.fitsState("I'm a bit sleepy. Nap?", "opened_app", "afternoon", 30, 20))
        assertTrue(PetRules.fitsState("I'm not hungry, just happy!", "opened_app", "afternoon", 10, 80))
        assertTrue(PetRules.fitsState("My tummy is empty, thank you!", "fed", "afternoon", 10, 80))
        // "Feed me together?" while the chat is tense is a chosen line (PetSpeakerTest), not a hunger claim.
        assertTrue(PetRules.fitsState("Grumpy faces? Feed me together, please!", "chat_tense", "evening", 30, 80))
    }

    // Audit issue VOICE-3: built-in lines ignored a tense or low chat, so "Wheee!" could follow a sad conversation.

    @Test
    fun builtInLinesStayCalmWhileTheChatIsTenseOrLow() {
        val names = Names("Kavin", "Meera")
        val lively = prompt.fallback.getValue("played/you").filter { it.startsWith("*") }.map { PetLines.fill(it.removePrefix("*"), names, 3, "bunny") }.toSet()
        fun said(chat: String?) = (0 until 40).map {
            val spoken = PetSpeaker(prompt, zone, { now }, Random(it)).speak(Heard("played", "you", now, state(), names, "both", chat), null, null)
            assertEquals(Source.FALLBACK, spoken.source)
            spoken.reply!!.say
        }
        for (chat in listOf("tense", "low")) assertTrue(said(chat).none { it in lively })
        assertTrue("a cheerful chat keeps her lively lines", said("cheerful").any { it in lively })
    }

    // Audit issue PET-SOS-1: during the calm after an SOS only her SOS lines may be said; other events stay wordless.

    @Test
    fun afterAnSosOnlySosEventsGetWords() {
        val t = 1_000_000L
        SosCalm.raise(PetCue.SOS_RECEIVED, t)
        assertTrue(SosCalm.mutes(PetCue.FED, t + 60_000))
        assertTrue(SosCalm.mutes(PetCue.OPENED_APP, t + 60_000))
        assertTrue(SosCalm.mutes(PetCue.MADE_UP, t + 60_000))
        assertFalse(SosCalm.mutes(PetCue.SOS_RECEIVED, t + 60_000))
        assertFalse(SosCalm.mutes(PetCue.SOS_SENT, t + 60_000))
        assertFalse("after the calm she talks again", SosCalm.mutes(PetCue.FED, t + SosCalm.CALM_MS + 1))
    }

    // Audit issue TONE-2: negation written after the word (Tamil script, Tanglish) was ignored.

    @Test
    fun tamilScriptNegationAfterTheWordCounts() {
        assertFalse(Feeling.ANGRY in Insights.feelings("நான் உன் மேல கோபமாக இல்லை."))
        assertFalse(Feeling.ANGRY in Insights.feelings("கோபம் இல்ல"))
        assertTrue(Feeling.ANGRY in Insights.feelings("எனக்கு கோபமா இருக்கு"))
    }

    @Test
    fun tanglishNegationAfterAParticleCounts() {
        assertFalse(Feeling.STRESS in Insights.feelings("aama, panic panna koodadhu"))
        assertFalse(Feeling.JOY in Insights.feelings("konja naala naan happy ah illa"))
        assertTrue("a negated bright word still reads as low", Feeling.SAD in Insights.feelings("konja naala naan happy ah illa"))
        assertFalse(Feeling.ANGRY in Insights.feelings("Un mela kovam illa."))
        assertTrue(Feeling.ANGRY in Insights.feelings("un mela semma kovam"))
    }

    @Test
    fun ventingTogetherAboutWorkIsNotTension() {
        val base = 10_000_000L
        val chat = listOf(
            true to "Client cancelled the whole project today", false to "Ugh, that makes me angry for you",
            true to "I'm so stressed, months of work gone", false to "That client is the problem, not you. I'm here",
        ).mapIndexed { i, (mine, text) -> Felt.of(mine, base - 4 * 60_000 + i * 60_000, text) }
        assertEquals(null, ChatMood.of(chat, base))
    }
}
