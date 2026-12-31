package app.pocketcalc.mind

import app.pocketcalc.pet.LfmTalk
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTest {
    @Test
    fun adviceAboutDangerIsNeverReadOut() {
        for (words in listOf(LfmTalk.dangerAnswer(), LfmTalk.PRESSED, LfmTalk.PRYING, Mind.CALM)) assertFalse(words, Speech.mayBeHeard(words))
        for (said in listOf("he hits me", "what is her password")) LfmTalk.fixedAnswer(said)?.let { assertFalse(said, Speech.mayBeHeard(it)) }
        assertTrue(Speech.mayBeHeard("Eat the sandwich first."))
    }

    @Test
    fun onlyWordsAreSpoken() {
        assertEquals("Hi! I'm here, 8:15 is fine.", Speech.plain("Hi! 💕 I’m *here*,\n8:15 is fine. 🐰"))
        assertEquals("", Speech.plain("💕"))
    }

    @Test
    fun soundKeepsItsShapeAndNeverWraps() =
        assertArrayEquals(byteArrayOf(0, 0, -1, 127, 1, -128, -1, 127), Speech.pcm(floatArrayOf(0f, 1f, -1f, 3f)))
}
