package app.pocketcalc.pet

import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import kotlin.random.Random
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PetSpeakerTest {
    private val zone: ZoneId = ZoneOffset.ofHoursMinutes(5, 30)
    private fun at(day: Int, hour: Int, minute: Int = 0) =
        LocalDateTime.of(2026, 12, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    private val prompt = PetPrompt(JSONObject(File("src/main/assets/pet/pet_prompt.json").readText()))

    @Before
    fun freshProcess() {
        PetSpeaker.modelStalled = false   // as after an app restart
    }
    private var now = at(20, 19)
    private fun speaker(timeoutMs: Long = PetSpeaker.REPLY_TIMEOUT_MS) = PetSpeaker(prompt, zone, { now }, Random(1), timeoutMs)

    private fun state(hunger: Int = 30, energy: Int = 80, streak: Int = 3) = PetState(
        name = "Mochi", species = Species.BUNNY, bornAt = at(1, 9), hunger = hunger, happiness = 70, energy = energy,
        bond = 50, careDays = 5, streak = streak, caredToday = true, partnerCaredToday = true,
    )

    private fun heard(type: String = "hugged", by: String = "partner", at: Long = now, names: Names = Names("Sunny", "Kiwi"), state: PetState = state()) =
        Heard(type, by, at, state, names, "both")

    private fun reply(say: String, mood: String = "loving", anim: String = "nuzzle") =
        """{"say":"$say","mood":"$mood","anim":"$anim","emote":""}"""

    /** A model that answers from a script and remembers what it was asked. */
    private class Fake(vararg replies: String?) : PetGenerator {
        private val script = ArrayDeque(replies.toList())
        val prompts = ArrayList<String>()
        override fun generate(prompt: String, grammar: String, seed: Int): String? {
            prompts += prompt
            return script.removeFirstOrNull()
        }
        override fun cancel() = Unit
        override fun resume() = Unit
    }

    /** A model that never finishes on its own: only cancel() ends it. */
    private class Slow : PetGenerator {
        private val stopped = CountDownLatch(1)
        var calls = 0
        override fun generate(prompt: String, grammar: String, seed: Int): String? {
            calls++
            stopped.await()
            return null
        }
        override fun cancel() = stopped.countDown()
        override fun resume() = Unit
    }

    private class Saved : PetMemory.Store {
        var text: String? = null
        var saves = 0
        override fun load() = text
        override fun save(text: String) {
            this.text = text
            saves++
        }
    }

    // Name mapping and the input

    @Test
    fun appNamesMapToModelEvents() {
        assertEquals("hugged", PetLines.event("hug"))
        assertEquals("fed", PetLines.event("feed"))
        assertEquals("played", PetLines.event("play"))
        assertEquals("petted", PetLines.event("pet"))
        assertEquals("poked", PetLines.event("poke"))
        assertEquals("fed", PetLines.event(Care.FEED))
        assertEquals("played", PetLines.event(Care.PLAY))
        assertEquals("hugged", PetLines.event(Care.HUG))
        assertEquals("petted", PetLines.event(Care.PET))
        assertNull(PetLines.event(Care.ADOPT))
        assertNull(PetLines.event(Care.RENAME))
        // Everything else already has the model's name, straight from pet_prompt.json's enums.
        for (type in prompt.events) assertEquals(type, PetLines.event(type))
    }

    @Test(expected = IllegalArgumentException::class)
    fun unknownEventsAreRefused() {
        PetLines.event("cuddle")
    }

    @Test
    fun hungerIsTheFullBarReversed() {
        assertEquals(20, PetLines.hunger(full = 80))
        assertEquals(100, PetLines.hunger(full = 0))
        // Just fed: the Full bar shows 85, so the model hears she's barely hungry.
        val fed = state(hunger = 15)
        assertEquals(85, PetLines.full(fed))
        val input = PetLines.input(fed, Names(null, null), "evening", "both", "fed", "you", emptyList(), null)
        assertTrue(input, "\"hunger\":15," in input)
        // The other bars already point the model's way: 100 = good.
        assertTrue(input, "\"happiness\":70,\"energy\":80,\"bond\":50}" in input)
    }

    @Test
    fun theInputKeepsTheTrainedKeyOrder() {
        val input = PetLines.input(state(), Names("Sunny", "Kiwi"), "evening", "both", "hugged", "partner", listOf("fed"), """{"days":3}""")
        val keys = listOf("\"pet\"", "\"state\"", "\"time\"", "\"streak\"", "\"online\"", "\"names\"", "\"event\"", "\"recent\"", "\"memory\"")
        assertEquals(keys.sortedBy { input.indexOf(it) }, keys)
        assertTrue(input, "\"names\":{\"you\":\"Sunny\",\"partner\":\"Kiwi\"}" in input)
        assertFalse("no nicknames, no names key", "\"names\"" in PetLines.input(state(), Names(null, null), "evening", "both", "fed", "you", emptyList(), null))
    }

    // The chat's mood: a word, never the messages

    @Test
    fun theChatMoodGoesAfterOnlineAndOnlyWhenThereIsOne() {
        val input = PetLines.input(state(), Names("Sunny", "Kiwi"), "evening", "both", "fed", "partner", listOf("hugged"), """{"days":3}""", "tense")
        val keys = listOf("\"online\"", "\"chat\"", "\"names\"", "\"event\"")
        assertEquals(keys.sortedBy { input.indexOf(it) }, keys)
        assertTrue(input, "\"chat\":\"tense\"" in input)
        assertFalse("\"chat\"" in PetLines.input(state(), Names("Sunny", "Kiwi"), "evening", "both", "fed", "partner", emptyList(), null))
        val order = JSONObject(File("src/main/assets/pet/pet_prompt.json").readText()).getJSONArray("input_key_order")
        assertEquals("the prompt file agrees", 5, (0 until order.length()).map { order.getString(it) }.indexOf("chat"))
    }

    @Test
    fun aTenseChatIsNeverKeptInHerMemory() {
        val saved = Saved()
        val memory = PetMemory(saved, zone)
        memory.log("fed", "you", at(18, 9))
        val before = saved.text
        speaker().speak(heard("chat_tense", "none").copy(chat = "tense"), Fake(reply("Hey you two, a hug for me?", "worried", "nuzzle")), memory)
        assertEquals("nothing logged", before, saved.text)
        val block = memory.build("chat_tense", now)!!
        assertFalse("never first, usual or rare: $block", "\"now\"" in block)
        assertEquals(setOf("days"), JSONObject(block).keys().asSequence().toSet())
    }

    @Test
    fun sheNeverCallsItAFightOrBlamesAnyone() {
        for (say in listOf("Please stop fighting, you two.", "It was Kiwi's fault!", "Who started it?", "No more arguing, okay?")) {
            assertEquals(say, Rejection.BANNED, rejectedFor(reply(say), good).rejected.first())
        }
        assertNull(PetLines.rejection(reply("Grumpy faces? Feed me together, please!"), PetLines.Check("chat_tense", 3, "evening", 30, 80, null, emptyList(), emptyList(), emptyList())))
    }

    @Test
    fun whileTheChatIsTenseSheMayBeWorried() {
        assertFalse("worried" in PetRules.allowed("fed", "evening", 30, 70, 80, 50).moods)
        assertTrue("worried" in PetRules.allowed("fed", "evening", 30, 70, 80, 50, chat = "tense").moods)
        assertEquals(listOf("worried", "calm", "loving", "sad"), PetRules.allowed("chat_tense", "evening", 30, 70, 80, 50, chat = "tense").moods)
        assertTrue(prompt.fallback.getValue("chat_tense/none").none { PetRules.takesSides(it) })
    }

    // Memory: build before log, and partner events at the time they happened

    @Test
    fun memoryIsBuiltBeforeTheEventIsLogged() {
        val saved = Saved()
        val memory = PetMemory(saved, zone)
        memory.log("fed", "you", at(18, 9))   // she has met them before, so there is a memory block
        val model = Fake(reply("Kiwi gives the warmest hugs."), reply("Another cozy hug from Kiwi."))
        val speaker = speaker()

        speaker.speak(heard("hugged"), model, memory)
        assertTrue("the first hug must read as first", "\"now\":\"first\"" in model.prompts[0])
        assertTrue("and then be logged", "hugged" in saved.text!!)

        now += 60_000
        speaker.speak(heard("hugged"), model, memory)
        assertFalse("the second one isn't first", "\"now\":\"first\"" in model.prompts[1])
    }

    @Test
    fun partnerEventsAreLoggedWhenTheyHappenedNotWhenTheyArrived() {
        val saved = Saved()
        val memory = PetMemory(saved, zone)
        val happened = at(20, 18, 30)   // arrives half an hour late, at 19:00
        speaker().speak(heard("fed", "partner", at = happened), null, memory)
        assertTrue(saved.text!!, "[\"fed\",\"partner\",$happened]" in saved.text!!)
    }

    // Each reason a reply is turned down, then the retry and the fallback

    private fun rejectedFor(vararg replies: String?, disliked: List<String> = emptyList(), names: Names = Names("Sunny", "Kiwi"), speaker: PetSpeaker = speaker()): Spoken {
        val model = Fake(*replies)
        val spoken = speaker.speak(heard(names = names), model, null, disliked)
        assertTrue("never more than one retry", model.prompts.size <= PetSpeaker.ATTEMPTS)
        return spoken
    }

    private fun assertRejected(reason: Rejection, spoken: Spoken) {
        assertEquals(Source.RETRIED, spoken.source)
        assertEquals(listOf(reason), spoken.rejected)
    }

    private val good = reply("Kiwi's hugs are the coziest.")

    @Test
    fun notJsonIsRejected() = assertRejected(Rejection.PARSE, rejectedFor("hugs!!", good))

    @Test
    fun aMadeUpFactIsRejected() = assertRejected(Rejection.GROUNDED, rejectedFor(reply("That was our 99th hug!"), good))

    @Test
    fun sleepyWhenSheIsNotIsRejected() = assertRejected(Rejection.STATE, rejectedFor(reply("I'm so sleepy, but hugs are nice."), good))

    @Test
    fun hungryWhenSheIsNotIsRejected() = assertRejected(Rejection.STATE, rejectedFor(reply("My tummy is rumbling, hug me anyway."), good))

    @Test
    fun aRecentLineIsRejected() {
        val speaker = speaker()
        speaker.speak(heard(), Fake(reply("Warm hugs are the best hugs.")), null)
        assertRejected(Rejection.REPEAT, rejectedFor(reply("Warm hugs are the best hugs!"), good, speaker = speaker))
    }

    @Test
    fun aDislikedLineIsRejected() =
        assertRejected(Rejection.REPEAT, rejectedFor(reply("What a cozy cuddle that was."), good, disliked = listOf("What a cozy cuddle that was!")))

    @Test
    fun nonAsciiIsRejected() = assertRejected(Rejection.NOT_ASCII, rejectedFor(reply("Hugs make me feel très happy."), good))

    @Test
    fun nonAsciiInTheirOwnWordsIsFine() {
        val spoken = rejectedFor(reply("Zoë hugged me so softly."), names = Names("Sunny", "Zoë"))
        assertEquals(Source.MODEL, spoken.source)
        assertEquals("Zoë hugged me so softly.", spoken.reply!!.say)
    }

    @Test
    fun knowsYoureOkayIsRejected() = assertRejected(Rejection.BANNED, rejectedFor(reply("Kiwi knows you're okay now."), good))

    @Test
    fun noReplyIsRetried() = assertRejected(Rejection.NO_REPLY, rejectedFor(null, good))

    @Test
    fun aGoodReplyIsShownAsIs() {
        val spoken = rejectedFor(good)
        assertEquals(Source.MODEL, spoken.source)
        assertEquals(emptyList<Rejection>(), spoken.rejected)
        assertEquals("Kiwi's hugs are the coziest.", spoken.reply!!.say)
    }

    @Test
    fun twoBadRepliesGiveAFallbackLineAndNoThirdTry() {
        val model = Fake("nope", reply("I'm so sleepy."), good)
        val spoken = speaker().speak(heard(), model, null)
        assertEquals(2, model.prompts.size)
        assertEquals(Source.FALLBACK, spoken.source)
        assertEquals(listOf(Rejection.PARSE, Rejection.STATE), spoken.rejected)
        assertTrue(spoken.reply!!.say in fallbackLines("hugged/partner", Names("Sunny", "Kiwi")))
    }

    @Test
    fun aSlowModelGivesAFallbackLineAfterTheTimeout() {
        val model = Slow()
        val started = System.nanoTime()
        val spoken = speaker(timeoutMs = 200).speak(heard(), model, null)
        val tookMs = (System.nanoTime() - started) / 1_000_000
        assertEquals(Source.FALLBACK, spoken.source)
        assertEquals(listOf(Rejection.TIMEOUT), spoken.rejected)
        assertEquals("no retry once time is up", 1, model.calls)
        // The clock may round a hair under the 200 ms it was given.
        assertTrue("took $tookMs ms", tookMs in 190..2_000)
        assertNotNull(spoken.reply)
    }

    /** Takes [tryMs] per reply and answers badly, unless cancelled first. */
    private class Plodding(private val tryMs: Long) : PetGenerator {
        private val stopped = CountDownLatch(1)
        var calls = 0
        override fun generate(prompt: String, grammar: String, seed: Int): String? {
            calls++
            return if (stopped.await(tryMs, java.util.concurrent.TimeUnit.MILLISECONDS)) null else "not json"
        }
        override fun cancel() = stopped.countDown()
        override fun resume() = Unit
    }

    @Test
    fun theTimeoutCoversBothTriesTogether() {
        val model = Plodding(tryMs = 300)
        val started = System.nanoTime()
        val spoken = speaker(timeoutMs = 400).speak(heard(), model, null)
        val tookMs = (System.nanoTime() - started) / 1_000_000
        // The first try fails at 300 ms; the retry is cut off at 400 ms in all, not allowed its own 400.
        assertEquals(2, model.calls)
        assertEquals(listOf(Rejection.PARSE, Rejection.TIMEOUT), spoken.rejected)
        assertEquals(Source.FALLBACK, spoken.source)
        assertTrue("took $tookMs ms", tookMs in 390..650) // clocks round differently
    }

    /** A model that never comes back, even when asked to stop: the stall seen on the phone. */
    private class Stuck : PetGenerator {
        var calls = 0
        override fun generate(prompt: String, grammar: String, seed: Int): String? {
            calls++
            Thread.sleep(60_000)
            return null
        }
        override fun cancel() = Unit
        override fun resume() = Unit
    }

    @Test
    fun aStuckModelNeverBlocksThePetAndIsNotUsedAgain() {
        val stuck = Stuck()
        val speaker = PetSpeaker(prompt, zone, { now }, Random(1), timeoutMs = 300, graceMs = 200)
        val started = System.nanoTime()
        val spoken = speaker.speak(heard(), stuck, null)
        val tookMs = (System.nanoTime() - started) / 1_000_000
        assertEquals(Source.FALLBACK, spoken.source)
        assertNotNull("a built-in line, at the timeout", spoken.reply)
        assertTrue("took $tookMs ms", tookMs in 300..1_500)
        assertTrue("marked stuck", PetSpeaker.modelStalled)
        // From now until a restart, the model isn't even asked: built-in lines at once.
        val fresh = Fake(good)
        val next = speaker.speak(heard("fed", "you"), fresh, null)
        assertEquals(Source.FALLBACK, next.source)
        assertEquals(0, fresh.prompts.size)
        assertEquals(1, stuck.calls)
    }

    @Test
    fun aSlowModelThatStopsWhenAskedIsNotStuck() {
        val spoken = speaker(timeoutMs = 200).speak(heard(), Slow(), null)
        assertEquals(Source.FALLBACK, spoken.source)
        assertFalse(PetSpeaker.modelStalled)
    }

    @Test
    fun noModelGivesAFallbackLineAtOnce() {
        val spoken = speaker().speak(heard("fed", "you"), null, null)
        assertEquals(Source.FALLBACK, spoken.source)
        assertEquals(emptyList<Rejection>(), spoken.rejected)
        assertTrue(spoken.reply!!.say in fallbackLines("fed/you", Names("Sunny", "Kiwi")))
        // A built-in line gets the first mood and animation the rules allow.
        assertEquals("happy", spoken.reply!!.mood)
        assertEquals("eat", spoken.reply!!.anim)
    }

    // Built-in lines

    /** Every line a key can give, placeholders filled. */
    private fun fallbackLines(key: String, names: Names, tired: Boolean = false, streak: Int = 3): Set<String> =
        (0 until 300).mapNotNull {
            val (type, by) = key.split("/")
            PetLines.fallback(prompt.fallback, type, by, names, streak, "bunny", tired, emptyList(), emptyList(), Random(it))
        }.toSet()

    @Test
    fun placeholdersAreFilled() {
        val none = Names(null, null)
        assertEquals("Guess who fed me? Your partner! So tasty.", PetLines.fill("Guess who fed me? {P}! So tasty.", none, 3, "bunny"))
        assertEquals("Your partner fed me! It was so yummy.", PetLines.fill("{P} fed me! It was so yummy.", none, 3, "bunny"))
        assertEquals("You and your partner did it. 7 days!", PetLines.fill("You and {P} did it. {S} days!", none, 7, "bunny"))
        assertEquals("You and Kiwi did it. 7 days!", PetLines.fill("You and {P} did it. {S} days!", Names(null, "Kiwi"), 7, "bunny"))
        assertEquals("Psst, over here! It's me, your fox.", PetLines.fill("Psst, over here! It's me, your {A}.", none, 3, "fox"))
        assertEquals("Hi Sunny. I like it when you visit.", PetLines.fill("Hi {Y}. I like it when you visit.", Names("Sunny", null), 3, "bunny"))
        assertEquals("Please call your partner now.", PetLines.fill("Please call {p} now.", none, 3, "bunny"))
        assertEquals("Your partner needs you now.", PetLines.fill("{P} needs you now.", none, 3, "bunny"))
    }

    @Test
    fun fallbackLinesAreCleanAndFilled() {
        for (key in prompt.fallback.keys) {
            for (line in fallbackLines(key, Names("Sunny", "Kiwi"), streak = 7)) {
                assertFalse("$key: $line", line.startsWith("*"))
                assertFalse("$key: $line", '{' in line || '}' in line)
                assertFalse("$key: $line", PetLines.BANNED in line.lowercase())
            }
        }
    }

    @Test
    fun yourNicknameLinesNeedYourNickname() {
        val without = fallbackLines("opened_app/you", Names(null, "Kiwi"))
        assertTrue(without.isNotEmpty())
        assertTrue(without.none { "Sunny" in it })
        assertTrue(fallbackLines("opened_app/you", Names("Sunny", "Kiwi")).any { "Sunny" in it })
    }

    @Test
    fun livelyLinesAreSkippedWhenTired() {
        val lively = prompt.fallback.getValue("played/you").filter { it.startsWith("*") }.map { it.removePrefix("*") }.toSet()
        val tired = fallbackLines("played/you", Names("Sunny", "Kiwi"), tired = true)
        assertTrue(tired.isNotEmpty())
        assertTrue(tired.none { it in lively || it.startsWith("Sunny, that was amazing") })
        assertTrue(fallbackLines("played/you", Names("Sunny", "Kiwi")).any { it in lively })
        assertTrue(PetLines.tired("late_night", 90))
        assertTrue(PetLines.tired("evening", 19))
        assertFalse(PetLines.tired("evening", 20))
    }

    @Test
    fun knowsYoureOkayIsNeverABuiltInLine() {
        assertTrue(prompt.fallback.getValue("location_shared/you").any { PetLines.BANNED in it.lowercase() })
        assertTrue(fallbackLines("location_shared/you", Names("Sunny", "Kiwi")).none { PetLines.BANNED in it.lowercase() })
    }

    @Test
    fun aDislikedBuiltInLineIsNeverUsed() {
        val all = fallbackLines("fed/you", Names(null, null))
        val disliked = all.first()
        val left = (0 until 300).mapNotNull {
            PetLines.fallback(prompt.fallback, "fed", "you", Names(null, null), 3, "bunny", false, emptyList(), listOf(disliked), Random(it))
        }.toSet()
        assertFalse(disliked in left)
    }

    // SOS

    @Test
    fun sosNeverReachesTheModelOrTheMemory() {
        val saved = Saved()
        val memory = PetMemory(saved, zone)
        memory.log("fed", "you", at(18, 9))
        val savesBefore = saved.saves
        val model = Fake(good, good)
        val speaker = speaker()
        for (type in PetBrain.SOS) {
            val spoken = speaker.speak(heard(type, if (type == "sos_sent") "you" else "partner", names = Names(null, null)), model, memory)
            assertEquals(Source.SOS, spoken.source)
            assertEquals(PetReply(spoken.reply!!.say, "worried", "look_around", ""), spoken.reply)
            assertTrue(spoken.reply!!.say in prompt.sos.getValue(type).map { PetLines.fill(it, Names(null, null), 0, "") })
            assertNull("no model input for an SOS", spoken.input)
        }
        assertEquals("the model was never asked", 0, model.prompts.size)
        assertEquals("nothing went into the memory", savesBefore, saved.saves)
        // Nor into the recent events the next prompt carries.
        speaker.speak(heard(), model, memory)
        assertTrue(model.prompts[0], "\"recent\":[]" in model.prompts[0])
        assertFalse(model.prompts[0], "sos" in model.prompts[0])
    }

    // A newer event takes over (PetTalk): the older one stays quiet

    @Test
    fun anEventNoLongerWantedIsLoggedButNeverAskedNorAnswered() {
        val saved = Saved()
        val memory = PetMemory(saved, zone)
        val model = Fake(good)
        val spoken = speaker().speak(heard("hugged"), model, memory, wanted = { false })
        assertEquals(Source.SKIPPED, spoken.source)
        assertNull("not even a built-in line", spoken.reply)
        assertEquals("the model was never asked", 0, model.prompts.size)
        assertTrue("still in her memory", "hugged" in saved.text!!)
    }

    @Test
    fun aNewerEventStopsTheModelMidReplyAndNoBuiltInLineFollows() {
        val model = Slow()
        val newest = java.util.concurrent.atomic.AtomicInteger(1)
        // The newer event: marks itself newest, then stops the model (as PetTalk.next does).
        Thread {
            Thread.sleep(150)
            newest.set(2)
            model.cancel()
        }.start()
        val started = System.nanoTime()
        val spoken = speaker(timeoutMs = 5_000).speak(heard(), model, null, wanted = { newest.get() == 1 })
        val tookMs = (System.nanoTime() - started) / 1_000_000
        assertEquals(Source.SKIPPED, spoken.source)
        assertNull(spoken.reply)
        assertEquals("no retry for an event nobody wants", 1, model.calls)
        assertTrue("stopped soon, not at the timeout: took $tookMs ms", tookMs < 1_500)
    }

    @Test
    fun sosIsNeverSkipped() {
        val spoken = speaker().speak(heard("sos_received", names = Names(null, null)), Fake(good), null, wanted = { false })
        assertEquals(Source.SOS, spoken.source)
        assertNotNull(spoken.reply)
    }

    /** A model that writes its replies a character at a time, as llama.cpp hands them over, and stops when told. */
    private class Streaming(vararg replies: String?) : PetGenerator {
        private val script = ArrayDeque(replies.toList())
        override fun generate(prompt: String, grammar: String, seed: Int): String? = script.removeFirstOrNull()
        override fun generateStreaming(prompt: String, grammar: String, seed: Int, soFar: (String) -> Boolean): String? {
            val raw = script.removeFirstOrNull() ?: return null
            for (i in 1..raw.length) if (!soFar(raw.substring(0, i))) return null
            return raw
        }
        override fun cancel() = Unit
        override fun resume() = Unit
    }

    @Test
    fun liveWordsShowAWholeCheckedSentenceAtATime() {
        val shown = ArrayList<String>()
        val line = "Kiwi hugged me! Sunny, your turn next?"
        val spoken = speaker().speak(heard(), Streaming(reply(line)), null, onWords = { shown += it })
        assertEquals(listOf("Kiwi hugged me!", line), shown)
        assertEquals(line, spoken.reply?.say)
        assertEquals(Source.MODEL, spoken.source)
    }

    @Test
    fun aLaterSentenceThatFailsIsCutAndWhatWasShownStays() {
        val shown = ArrayList<String>()
        val spoken = speaker().speak(heard(), Streaming(reply("Kiwi hugged me! No more fighting, you two.")), null, onWords = { shown += it })
        assertEquals(listOf("Kiwi hugged me!"), shown)
        assertEquals("Kiwi hugged me!", spoken.reply?.say)
    }

    @Test
    fun aFirstSentenceThatFailsIsNeverShownAndSheTriesAgain() {
        val shown = ArrayList<String>()
        val spoken = speaker().speak(
            heard(), Streaming(reply("Stop the fight, Kiwi. Hug Sunny."), reply("Kiwi hugged me! So warm.")), null,
            onWords = { shown += it },
        )
        assertEquals(listOf("Kiwi hugged me!", "Kiwi hugged me! So warm."), shown)
        assertEquals(Source.RETRIED, spoken.source)
        assertEquals(listOf(Rejection.BANNED), spoken.rejected)
    }
}
