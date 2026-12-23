package app.pocketcalc.together

import app.pocketcalc.together.Insights.Feeling
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InsightsTest {
    @Test
    fun englishTanglishTamilAndEmoji() {
        assertEquals(mapOf(Feeling.JOY to 1), Insights.feelings("I'm so happy today"))
        assertEquals(mapOf(Feeling.LOVE to 2), Insights.feelings("love you chellam"))
        assertEquals(mapOf(Feeling.ANGRY to 1), Insights.feelings("romba kovama iruku"))
        assertEquals(mapOf(Feeling.SAD to 1), Insights.feelings("எனக்கு சோகமா இருக்கு"))
        assertEquals(mapOf(Feeling.LOVE to 1, Feeling.JOY to 1), Insights.feelings("😍😂"))
        assertEquals(emptyMap<Feeling, Int>(), Insights.feelings("reached office, call later"))
    }

    @Test
    fun negationTurnsBrightWordsLow() {
        assertEquals(mapOf(Feeling.SAD to 1), Insights.feelings("not happy with this"))
        assertEquals(mapOf(Feeling.SAD to 1), Insights.feelings("happy illa da"))
        // "not angry" isn't a feeling either way.
        assertEquals(emptyMap<Feeling, Int>(), Insights.feelings("I'm not angry"))
    }

    @Test
    fun aDayIsSummarisedGently() {
        assertNull(Insights.summarize(emptyList()))
        val quiet = Insights.summarize(listOf("ok reached", "where are you"))!!
        assertEquals(Feeling.CALM, quiet.top)
        val bright = Insights.summarize(listOf("miss you baby ❤️ love you", "semma happy today 😂", "so tired"))!!
        assertEquals(Feeling.LOVE, bright.top)
        assertTrue(bright.valence > 50)
        val heavy = Insights.summarize(listOf("so much tension", "exam stress", "sad 😢"))!!
        assertTrue(heavy.valence < -50)
    }
}
