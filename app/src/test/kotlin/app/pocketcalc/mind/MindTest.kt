package app.pocketcalc.mind

import app.pocketcalc.chat.WirePayload
import app.pocketcalc.data.Recordings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MindTest {
    private fun row(mine: Boolean, text: String, seen: String? = null) = TalkRow(0, 0, mine, text, null, null, seen)

    @Test
    fun onlyAnsweredTurnsGoBackToHer() {
        val turns = Mind.turns(listOf(row(false, "left over"), row(true, "hi"), row(false, "hello"), row(true, "", "The photo seems to show: a dog"), row(false, "cute"), row(true, "no answer")))
        assertEquals(listOf("hi", "Look at this! (The photo seems to show: a dog)"), turns.map { it.person })
        assertEquals(listOf("hello", "cute"), turns.map { it.mochi })
    }

    @Test
    fun somethingSaidAloudHasAPlaceBeforeItsWords() =
        assertEquals(listOf("(a voice message)"), Mind.turns(listOf(row(true, ""), row(false, "oh no"))).map { it.person })

    @Test
    fun whatSheSawIsMarkedAsAGuess() {
        assertEquals("Leo told you: I got the job", Memories.told(Memories.TOLD, "Leo", "I got the job"))
        assertEquals("Leo sent a photo. It seems to show: a cat.", Memories.told("photo", "Leo", "a cat."))
        assertEquals("Leo, in a call: see you", Memories.told(Memories.CALL, "Leo", "see you"))
        assertEquals("Leo: see you", Memories.told("text", "Leo", "see you"))
    }

    @Test
    fun likenessOfPackedVectors() {
        val a = Memories.pack(floatArrayOf(1f, 0f, 0f))
        assertEquals(1f, Memories.likeness(a, a), 1e-4f)
        assertEquals(0f, Memories.likeness(a, Memories.pack(floatArrayOf(0f, 1f, 0f))), 1e-4f)
        assertEquals(0f, Memories.likeness(a, ByteArray(3)), 0f)
    }

    @Test
    fun wordsWorthMatching() = assertEquals(setOf("beach", "trip"), Memories.words("What about the Beach trip?"))

    @Test
    fun piecesOfSpeechBecomeSentences() = assertEquals(
        listOf(Heard(0, 2_000, "I booked the dentist."), Heard(2_000, 3_000, "And then"), Heard(9_000, 9_500, "bye")),
        Mind.sentences(listOf(Heard(0, 1_000, "I booked"), Heard(1_000, 2_000, "the dentist."), Heard(2_000, 3_000, "And then"), Heard(9_000, 9_500, "bye"))),
    )

    @Test
    fun soundBecomes16kHz() {
        for (rate in listOf(8_000, 16_000, 44_100, 48_000)) {
            val out = Media.Samples()
            // In uneven pieces, as decoders give it.
            var left = rate
            while (left > 0) minOf(left, 1_023).let { out.add(ShortArray(it) { 100 }, rate); left -= it }
            val sound = out.take()
            assertEquals("$rate", 16_000f, sound.size.toFloat(), 2f)
            assertTrue("$rate", sound.drop(2).all { it.toInt() in 99..100 })
        }
    }

    @Test
    fun wordsOfACallSurviveTheTrip() {
        val words = listOf(Heard(0, 900, "hey \"you\""), Heard(1_000, 2_000, "ça va"))
        assertEquals(words, Recordings.read(Recordings.write(words)))
        val id = "0".repeat(8) + "-0000-0000-0000-" + "0".repeat(12)
        for (sent in listOf(WirePayload.CallTrack(id, id, 1, 3, 5_000, "AAAA"), WirePayload.CallWords(id, id, Recordings.write(words)), WirePayload.CallForget(id, id))) {
            assertEquals(sent, WirePayload.decode(sent.encode()))
        }
        assertThrows(IllegalArgumentException::class.java) { WirePayload.decode(WirePayload.CallTrack(id, id, 3, 3, 5_000, "AAAA").encode()) }
        assertThrows(IllegalArgumentException::class.java) { WirePayload.decode(WirePayload.CallForget(id, "../x").encode()) }
    }
}
