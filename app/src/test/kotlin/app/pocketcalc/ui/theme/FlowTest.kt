package app.pocketcalc.ui.theme

import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FlowTest {
    private val words = List(120) { Word(18f + it % 7 * 6f, 5f) }

    @Test
    fun withNothingInTheWayWordsFillTheLines() {
        val placed = flow(listOf(Word(40f, 5f), Word(40f, 5f), Word(40f, 5f)), 90f, 20f, null, 0f)
        assertEquals(listOf(0f, 45f, 0f), placed.x.toList())
        assertEquals(listOf(0f, 0f, 20f), placed.y.toList())
        assertEquals(40f, placed.height, 0f)
    }

    @Test
    fun noWordTouchesTheRoundThingWhereverItIs() {
        for (cx in 0..300 step 25) for (cy in 0..200 step 20) {
            val round = Round(cx.toFloat(), cy.toFloat(), 40f)
            val placed = flow(words, 300f, 20f, round, 48f)
            words.forEachIndexed { i, word ->
                val nearX = round.x.coerceIn(placed.x[i], placed.x[i] + word.width)
                val nearY = round.y.coerceIn(placed.y[i], placed.y[i] + 20f)
                assertTrue("word $i at $cx,$cy", hypot(nearX - round.x, nearY - round.y) >= 39.4f)
                assertTrue(placed.x[i] >= 0f && placed.x[i] + word.width <= 300.5f)
            }
            // In reading order: down, or further right on the same line.
            for (i in 1 until words.size) assertTrue(placed.y[i] > placed.y[i - 1] || abs(placed.y[i] - placed.y[i - 1]) < 0.1f && placed.x[i] > placed.x[i - 1])
        }
    }

    @Test
    fun aLineEndStartsANewLineAndAWideWordStillGoesIn() {
        val placed = flow(listOf(Word(10f, 0f, ends = true), Word(0f, 0f, ends = true), Word(500f, 5f), Word(10f, 5f)), 100f, 20f, Round(50f, 45f, 30f), 20f)
        assertEquals(0f, placed.y[0], 0f)
        assertEquals(20f, placed.y[1], 0f)
        assertTrue("below what's in the way", placed.y[2] >= 75f)
        assertTrue(placed.y[3] > placed.y[2])
    }

    @Test
    fun textIsCutWhereLinesMayBreakAndNothingIsLost() {
        for (text in listOf("Dear you,\n\nit's *late* and I can't sleep.", "春天到了。我想你 🚀", "a", "")) assertEquals(text, pieces(text).joinToString(""))
    }
}
