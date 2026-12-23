package app.pocketcalc.intro

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AsciiClipTest {
    private fun clip(cols: Int, rows: Int, frames: Int, cells: ByteArray, magic: String = "ASC1"): ByteArray {
        val raw = ByteBuffer.allocate(12 + cells.size)
            .put(magic.toByteArray())
            .putShort(cols.toShort()).putShort(rows.toShort()).putShort(frames.toShort()).putShort(100)
            .put(cells)
            .array()
        return ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(raw) } }.toByteArray()
    }

    @Test
    fun decodesCellsAndRows() {
        // Two frames of 3x2: frame 1 is frame 0 shifted up one ramp step.
        val cells = byteArrayOf(0, 1, 9, 2, 3, 4, 1, 2, 9, 3, 4, 5)
        val parsed = AsciiClip.parse(clip(3, 2, 2, cells))
        assertEquals(3, parsed.cols)
        assertEquals(2, parsed.rows)
        assertEquals(2, parsed.frameCount)
        assertEquals(100, parsed.frameMillis)
        assertEquals(9, parsed.cell(0, 0, 2))
        assertEquals(" .@", parsed.rowText(0, 0))
        assertEquals(":-=", parsed.rowText(0, 1))
        assertEquals("-=+", parsed.rowText(1, 1))
    }

    @Test
    fun rejectsBadMagicSizeOrCells() {
        assertThrows(IllegalArgumentException::class.java) { AsciiClip.parse(clip(1, 1, 1, byteArrayOf(0), magic = "NOPE")) }
        assertThrows(IllegalArgumentException::class.java) { AsciiClip.parse(clip(2, 1, 1, byteArrayOf(0))) }
        assertThrows(IllegalArgumentException::class.java) { AsciiClip.parse(clip(1, 1, 1, byteArrayOf(10))) }
    }

    @Test
    fun clearingBlanksTheMaskInEveryFrame() {
        val cells = ByteArray(2 * 3 * 2) { 9 } // two frames of 2 columns x 3 rows, all bright
        val clip = AsciiClip.parse(clip(2, 3, 2, cells))
        val cleared = clip.cleared { row, col -> row == 1 && col == 1 }
        for (frame in 0 until 2) {
            assertEquals("@@", cleared.rowText(frame, 0))
            assertEquals("@ ", cleared.rowText(frame, 1))
            assertEquals("@@", cleared.rowText(frame, 2))
        }
        // The original is untouched.
        assertEquals("@@", clip.rowText(0, 1))
    }
}
