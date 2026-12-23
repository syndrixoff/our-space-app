package app.pocketcalc.intro

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class AsciiTextTest {
    @Test
    fun coverageMapsOntoTheRampPerCell() {
        // A 2×1 grid of 2×2-pixel cells: left cell fully covered, right cell half covered.
        val full = 255.toByte()
        val alpha = byteArrayOf(
            full, full, full, 0,
            full, full, full, 0,
        )
        val cells = AsciiText.cellsFromCoverage(alpha, stride = 4, cellW = 2, cellH = 2, cols = 2, rows = 1)
        // Full coverage is the brightest character; half coverage lands mid-ramp (floor of 4.5).
        assertArrayEquals(intArrayOf(9, 4), cells)
    }

    @Test
    fun haloSurroundsLettersByOneCell() {
        // 5x3 grid with a single lit cell in the middle.
        val cells = IntArray(15).also { it[7] = 9 }
        val halo = AsciiText.halo(cells, cols = 5, rows = 3)
        val expected = booleanArrayOf(
            false, true, true, true, false,
            false, true, true, true, false,
            false, true, true, true, false,
        )
        assertArrayEquals(expected, halo)
    }

    @Test
    fun respectsRowStridePadding() {
        // One 1×1-pixel cell per column, with two padding bytes at the end of each row.
        val alpha = byteArrayOf(0, 255.toByte(), 7, 7)
        val cells = AsciiText.cellsFromCoverage(alpha, stride = 4, cellW = 1, cellH = 1, cols = 2, rows = 1)
        assertArrayEquals(intArrayOf(0, 9), cells)
    }
}
