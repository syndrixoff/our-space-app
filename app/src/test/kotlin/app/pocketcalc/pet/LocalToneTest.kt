package app.pocketcalc.pet

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalToneTest {
    private val now = 10_000_000L
    private val model by lazy { LocalTone.load { File("src/main/assets", LocalTone.ASSET).inputStream() } }
    private val guard by lazy { PlayGuard.load { File("src/main/assets", PlayGuard.ASSET).inputStream() } }
    private val indirect = listOf("You keep interrupting me", "You never listen either",
        "Stop talking over me", "I don't want to argue with you anymore")

    private fun turns(lines: List<String>, reversed: Boolean = false) =
        lines.mapIndexed { i, line -> ToneTurn((i % 2 == 0) != reversed, now - 5 + i, line) }

    @Test fun ordinarySpeechCannotBreakAQuietWindow() {
        for (cue in PetCue.entries) for (reaction in ChatReaction.entries) {
            val sos = cue == PetCue.SOS_SENT || cue == PetCue.SOS_RECEIVED
            if (reaction in setOf(ChatReaction.PAUSE,ChatReaction.SOS,ChatReaction.LOW)) {
                assertEquals(sos,reaction.allowsWords(cue))
            }
            if (reaction == ChatReaction.TENSE) assertEquals(sos || cue == PetCue.CHAT_TENSE,reaction.allowsWords(cue))
            if (!reaction.quiet) check(reaction.allowsWords(cue))
        }
    }

    @Test fun sharedWarmthIsSilentAndRejectionWinsOverEarlierAffection() {
        val pairs = listOf("I love you" to "I love you too", "तुमसे प्यार है" to "मुझे भी तुमसे प्यार है",
            "tumse pyaar hai" to "mujhe bhi tumse pyaar hai", "உன்னை நேசிக்கிறேன்" to "நானும் உன்னை நேசிக்கிறேன்",
            "unna nesikkiren" to "naanum unna nesikkiren")
        for ((a,b) in pairs) for (reverse in listOf(false,true)) {
            val tone = LocalTone.guarded(turns(listOf(a,b),reverse),now,{ model },{ guard })
            assertEquals(Tone("loving",null),tone)
        }
        for (last in listOf("I don’t love you","You hurt me","I'll hit you","मुझे तुमसे प्यार नहीं है","un mela kovam")) {
            val batch = turns(listOf("love you","love you too","hugs",last))
            val result = LocalTone.guarded(batch, now, { model }, { guard })
            check(ChatReaction.of(result.expression,false,90,14).quiet)
            check(result.eventMood == null)
        }
        val batch = turns(listOf("please leave me alone","love you","❤️","love you too"))
        assertEquals(Tone(null,null,true),LocalTone.guarded(batch,now,{ model },{ guard }))
    }

    @Test fun directBoundariesQuietPlayWithoutVoiceOrModelDependency() {
        val boundaries = listOf(
            "Stop messaging me, I'm done talking tonight.", "Leave me alone, I'm closing this chat now.",
            "बस करो, अब मुझे तुमसे बात नहीं करनी।", "मुझे अकेला छोड़ दो, मैं यह बातचीत बंद कर रहा हूँ।",
            "Bas kar, mujhe ab tumse baat nahi karni.", "Mujhe akela chhod do, main chat band kar raha hoon.",
            "இனி என்னிடம் பேசாதீர்கள், நிறுத்துங்கள்.", "என்னைத் தனியாக விடுங்கள், இந்த உரையாடலை முடிக்கிறேன்.",
            "Podhum, ennakitta pesathinga, nippatunga.", "Ennai thaniya vidunga, naan chat mudikkaren."
        )
        for (text in boundaries) {
            check(LocalTone.asksForSpace(text)) { text }
            val batch = turns(listOf("love you", "miss you", "hugs", text))
            val result = LocalTone.guarded(batch, now, { model }, { throw AssertionError("Guard not needed") })
            assertEquals(text, Tone(null, null, true), result)
        }
    }

    @Test fun quotedNegatedAndUnrelatedRequestsDoNotForceAPause() {
        val controls = listOf(
            "My cousin told her roommate to stop singing, then they both laughed.",
            "I don't want you to stop, please keep telling the story.",
            "Please don't stop messaging me", "I need space for photos", "The line was “leave me alone!”",
            "मेरी बहन ने दोस्त से कहा \"बस करो\", फिर दोनों हँस पड़ीं।",
            "ऐसा नहीं है कि मैं बात बंद करना चाहता हूँ, आप बताते रहिए।",
            "Mera bhai bola \"bas kar yaar\" aur phir dono hans pade.",
            "Mujhe chat band nahi karni, tum bolte raho.", "Bas karo, too funny!",
            "என் தம்பி நண்பனிடம் \"நிறுத்து\" என்றான், பிறகு இருவரும் சிரித்தார்கள்.",
            "நீங்கள் நிறுத்த வேண்டாம், தொடர்ந்து சொல்லுங்கள்.",
            "Avan friend-ta \"nillu da\" nu sonnan, apram rendu perum sirichanga.",
            "Nee nippattha vendam, thodarnthu sollu."
        )
        for (text in controls) check(!LocalTone.asksForSpace(text)) { text }
    }

    @Test fun pauseDoesNotCreateAMoodOrSpokenEvent() {
        val guard = PlayGuard.load { File("src/main/assets", PlayGuard.ASSET).inputStream() }
        for (reverse in listOf(false, true)) {
            val batch = turns(listOf("Please leave me alone", "I need space too"), reverse)
            val result = LocalTone.guarded(batch, now, { model }, { guard })
            assertEquals(Tone(null, null, true), result)
            for (hour in 0..23) for (energy in 0..100) {
                assertEquals(ChatReaction.SOS, ChatReaction.of(result.expression, true, energy, hour))
                val r = ChatReaction.of(result.expression, false, energy, hour)
                check(r.quiet && r.entry == null)
                for (a in Anim.entries) {
                    val move = r.resolve(a)
                    check(move in setOf(Anim.LOOK_AROUND, Anim.EAT, Anim.SLEEP, Anim.YAWN))
                    check(r.resolve(move) == move)
                }
            }
            val love = turns(listOf("love you", "miss you", "hugs", "ok"), reverse)
            assertEquals(Tone("loving","loving"), LocalTone.guarded(love, now, { model }, { guard }))
            assertEquals(Tone("loving","loving"), LocalTone.guarded(love, now, { model }, { error("missing") }))
        }
    }

    @Test fun guardSkipsIncompleteStaleOrOversizedWindows() {
        val both = turns(listOf("hey", "ok"))
        for (batch in listOf(emptyList(), both.take(1), both.map { ToneTurn(true,it.at,it.text) },
            both.map { ToneTurn(it.mine, now - ChatMood.WINDOW_MS - 1, it.text) },
            turns(listOf("hey", "z".repeat(513))))) {
            assertEquals(Tone(null,null), LocalTone.guarded(batch, now, { model }, { throw AssertionError("Must skip") }))
        }
    }

    @Test fun matchesExportIncludingEmojiAndTanglish() {
        fun check(input: String, label: String, probability: Double) {
            val (name, score) = model.predict(input)
            assertEquals(label, name)
            assertEquals(probability, score, 1e-8)
        }
        check("a: We won! 🎉 b: Yay! a: So happy right now b: We did it", "cheerful", 0.6821390818)
        check("a: miss u chellam b: love u too a: en thangam ❤️ b: seekiram va", "loving", 0.7969611745)
        check("a: I feel so lonely today b: Want a call? a: I'm still sad about moving b: I'm here", "low", 0.8523914485)
    }

    @Test fun indirectConflictChangesExpressionWithoutAnnouncingAFight() {
        for (reverse in listOf(false, true)) {
            val result = LocalTone.analyze(turns(indirect, reverse), now) { model }
            assertEquals(Tone("tense", null), result)
            assertEquals(ChatReaction.TENSE, ChatReaction.of(result.mood, false, 80, 14))
        }
    }

    @Test fun avoidsScoringMissingOneSidedOrExpiredContext() {
        val messages = turns(indirect)
        for (batch in listOf(emptyList(), messages.take(3), messages.map { ToneTurn(true, it.at, it.text) },
            messages.map { ToneTurn(it.mine, now - ChatMood.WINDOW_MS - 1, it.text) },
            messages.map { ToneTurn(it.mine, now + 1, it.text) })) {
            assertEquals(Tone(null, null), LocalTone.analyze(batch, now) { throw AssertionError("Should skip") })
        }
    }

    @Test fun invalidWeightsDoNotBreakRulesOrCreateEvents() {
        val love = turns(listOf("love you", "miss you", "hugs", "ok"))
        assertEquals(Tone("loving", "loving"), LocalTone.analyze(love, now) { throw AssertionError("Rule wins") })
        assertEquals(Tone(null, null), LocalTone.analyze(turns(indirect), now) { LocalTone.read("broken".byteInputStream()) })
    }

    @Test fun recentRidiculeOverridesEarlierPlayWithoutAnnouncingAFight() {
        val endings = listOf(
            "Of course, you looked pathetic and I wanted them to laugh at you",
            "मेरा मज़ाक मत उड़ाओ", "Mera mazaak mat banao",
            "என்னை கிண்டல் பண்ணாத", "Enna kindal pannadha"
        )
        for (line in endings) for (reverse in listOf(false, true)) {
            val tone = LocalTone.analyze(turns(listOf("haha 😂", "hahaha 😂", "LOL 😂", line), reverse), now) {
                error("The objection must override positive cues even without weights")
            }
            assertEquals(line, Tone("tense", null), tone)
            val reaction = ChatReaction.of(tone.mood, false, 90, 14)
            check(reaction.quiet)
            for (request in Anim.entries) {
                check(reaction.resolve(request) in setOf(Anim.LOOK_AROUND, Anim.NUZZLE, Anim.SLEEP, Anim.EAT, Anim.YAWN))
            }
            assertEquals(ChatReaction.SOS, ChatReaction.of(tone.mood, true, 90, 14))
        }
    }

    @Test fun ordinarySharedJokeAndPastObjectionCanStillBecomeWarm() {
        for (first in listOf("Stop laughing at me", "That was a funny clip")) {
            val batch = turns(listOf(first, "love you", "miss you", "hugs"))
            assertEquals(Tone("loving", "loving"), LocalTone.analyze(batch, now) { model })
        }
    }
}
