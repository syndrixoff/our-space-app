package app.pocketcalc.together

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WordMagicTest {
    @Test
    fun sweetWordsSetOffTheirMoment() {
        assertEquals(WordMagic.LOVE, WordMagic.of("I love you so much"))
        assertEquals(WordMagic.LOVE, WordMagic.of("miss u ❤️"))
        assertEquals(WordMagic.NIGHT, WordMagic.of("Good night, love you"))
        assertEquals(WordMagic.MORNING, WordMagic.of("gm!"))
        assertEquals(WordMagic.HUG, WordMagic.of("sending hugs"))
        assertEquals(WordMagic.KISS, WordMagic.of("ummmaaa muahhh"))
        assertEquals(WordMagic.PARTY, WordMagic.of("Happy birthday kutty"))
        assertEquals(WordMagic.LAUGH, WordMagic.of("hahahaha"))
        assertEquals(WordMagic.LAUGH, WordMagic.of("😂"))
        assertEquals(WordMagic.LOVE, WordMagic.of("காதல்"))
    }

    @Test
    fun upsetOrPlainWordsSetOffNothing() {
        for (text in listOf(
            "I don't love this", "I hate you lol", "stop laughing haha", "sorry, love you", "ok", "the programmer", "shugs", "lovely weather",
            "⚠️ THREAT: someone tried to hug the phone", "had a long day and " + "x".repeat(80) + " love you",
        )) assertNull(text, WordMagic.of(text))
    }
}
