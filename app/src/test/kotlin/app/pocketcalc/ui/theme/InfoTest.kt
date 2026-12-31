package app.pocketcalc.ui.theme

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InfoTest {
    private val window = IntSize(1_000, 2_000)
    private val bubble = IntSize(600, 200)
    private fun at(x: Int, y: Int, size: IntSize = bubble) = Beside(10, 40).calculatePosition(IntRect(x, y, x + 100, y + 100), window, LayoutDirection.Ltr, size)

    @Test
    fun theBubbleSitsUnderItsIconAndOverItAtTheBottom() {
        assertEquals(IntOffset(200, 610), at(450, 500))
        assertEquals(IntOffset(200, 1_590), at(450, 1_800))
    }

    @Test
    fun itNeverLeavesTheWindow() {
        assertEquals(40, at(0, 500).x)
        assertEquals(360, at(900, 500).x)
        assertTrue(at(900, 500, IntSize(1_200, 1_900)).run { x >= 0 && y >= 0 })
    }
}
