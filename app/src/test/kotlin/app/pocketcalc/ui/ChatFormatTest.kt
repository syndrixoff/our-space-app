package app.pocketcalc.ui

import app.pocketcalc.ui.ChatFormat.Run
import app.pocketcalc.ui.ChatFormat.Style
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatFormatTest {
    private fun plain(text: String) = Run(text, emptySet())

    @Test
    fun theFourStylesHideTheirMarkers() {
        assertEquals(listOf(plain("I "), Run("love", setOf(Style.BOLD)), plain(" you")), ChatFormat.runs("I *love* you"))
        assertEquals(listOf(Run("so", setOf(Style.ITALIC)), plain(" much")), ChatFormat.runs("_so_ much"))
        assertEquals(listOf(Run("late", setOf(Style.STRIKE)), plain(" early")), ChatFormat.runs("~late~ early"))
        assertEquals(listOf(plain("run "), Run("ls -a", setOf(Style.MONO))), ChatFormat.runs("run `ls -a`"))
        assertEquals(listOf(Run("a *b*", setOf(Style.MONO))), ChatFormat.runs("```a *b*```"))
    }

    @Test
    fun stylesNest() {
        assertEquals(
            listOf(Run("very ", setOf(Style.BOLD)), Run("much", setOf(Style.BOLD, Style.ITALIC))),
            ChatFormat.runs("*very _much_*"),
        )
    }

    @Test
    fun ordinaryTextStaysAsTyped() {
        for (text in listOf("2*3*4", "snake_case_name", "a * b", "* not bold *", "*open", "price ~ 5", "_", "", "line*\nbreak*")) {
            assertEquals(text, ChatFormat.runs(text).joinToString("") { it.text })
            assertEquals("'$text' has no styles", true, ChatFormat.runs(text).all { it.styles.isEmpty() })
        }
    }

    @Test
    fun punctuationAroundMarkersIsFine() {
        assertEquals(listOf(plain("("), Run("yes", setOf(Style.BOLD)), plain(")!")), ChatFormat.runs("(*yes*)!"))
    }
}
