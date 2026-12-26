package app.pocketcalc.pet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PetTextTest {
    @Test
    fun anEmojiStillArrivingIsLeftOutUntilItsWhole() {
        val heart = "💛".toByteArray()
        val start = "{\"say\":\"Hi\"".toByteArray()
        assertEquals("{\"say\":\"Hi\"", PetText.complete(start + heart.copyOf(2)))
        assertEquals("{\"say\":\"Hi\"💛", PetText.complete(start + heart))
    }

    @Test
    fun theWordsAreEverythingUpToTheClosingQuote() {
        assertNull(PetText.say("{\"sa"))
        assertEquals("Sunny, Kiwi" to false, PetText.say("{\"say\":\"Sunny, Kiwi"))
        assertEquals("Hi!" to true, PetText.say("{\"say\":\"Hi!\",\"mood\":\"happy\""))
    }

    @Test
    fun onlyWholeSentencesAreShownUntilTheEnd() {
        assertEquals("", PetText.ready("Sunny, Kiwi", false))
        assertEquals("", PetText.ready("Sunny, Kiwi!", false))
        assertEquals("Sunny, Kiwi!", PetText.ready("Sunny, Kiwi! Soft", false))
        assertEquals("Sunny, Kiwi! Soft voices?", PetText.ready("Sunny, Kiwi! Soft voices? I", false))
        assertEquals("Sunny, Kiwi! Soft voices? I'm here.", PetText.ready("Sunny, Kiwi! Soft voices? I'm here.", true))
    }
}
