package app.pocketcalc.ui.theme

import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MainColorTest {
    /** Every colour the screens use for words, on everything they're written on. */
    @Test
    fun wordsCanBeReadOnEveryLook() {
        for (plain in LookBook.all) for (accent in listOf<MainColor?>(null) + MainColor.entries) {
            val look = plain.with(accent)
            val name = "${look.name}, ${accent?.label ?: "its own"}"
            val words = mapOf(
                "text" to look.text, "dim" to look.dim, "faint" to look.faint, "roseText" to look.roseText,
                "mintText" to look.mintText, "danger" to look.danger, "butterLine" to look.butterLine,
            )
            val papers = mapOf("night" to look.night, "doodle" to look.doodle, "glass" to look.glass, "high" to look.high, "hero" to look.hero)
            for ((word, color) in words) for ((paper, under) in papers) {
                assertTrue("$name: $word on $paper is ${contrast(color, under)}", contrast(color, under) >= READABLE)
            }
            assertTrue("$name: an error in its box", contrast(look.danger, mix(look.night, look.danger, 0.12f)) >= READABLE)
            for (fill in listOf(look.rose, look.butter, look.cream)) assertTrue("$name: ink on a fill", contrast(look.ink, fill) >= READABLE)
            assertTrue("$name: ink on mint", contrast(look.tealInk, look.mint) >= READABLE)
        }
    }

    @Test
    fun everyAccentCanBeReadOnEveryLook() {
        for (look in LookBook.dark + LookBook.light) for (accent in MainColor.entries) {
            val made = look.with(accent)
            assertTrue("${look.name}, ${accent.label}: text on it", contrast(made.rose, made.ink) >= 4.5f)
            assertTrue("${look.name}, ${accent.label}: as text, ${contrast(made.roseText, made.night)}", contrast(made.roseText, made.night) >= 4.5f)
        }
    }

    @Test
    fun withoutOneTheLookIsUntouched() = assertSame(LookBook.Plum, LookBook.Plum.with(null))
}
