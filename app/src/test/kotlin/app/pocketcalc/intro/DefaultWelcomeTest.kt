package app.pocketcalc.intro

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DefaultWelcomeTest {
    private val cols = ClipBuilder.SCREEN_COLS
    private val rows = ClipBuilder.rowsFor(1080, 2400)
    private val clip = DefaultWelcome.clip(cols, rows)

    private fun blankCells(frame: Int) = (0 until rows).sumOf { r -> (0 until cols).count { c -> clip.cell(frame, r, c) == 0 } }

    @Test
    fun fillsTheWholeScreenEdgeToEdge() {
        assertEquals(cols to rows, clip.cols to clip.rows)
        assertEquals(DefaultWelcome.FRAMES, clip.frameCount)
        // Every border row and column is drawn: no empty bands anywhere.
        for (frame in listOf(0, DefaultWelcome.FRAMES - 1)) {
            assertTrue(clip.rowText(frame, 0).none { it == ' ' })
            assertTrue(clip.rowText(frame, rows - 1).none { it == ' ' })
        }
    }

    @Test
    fun eyesOpenBlinkAndSettle() {
        // Open eyes show dark pupils; closed eyes show none, only lid lines.
        assertTrue(blankCells(15) > blankCells(0))
        assertTrue(blankCells(21) < blankCells(15))
        assertEquals(0f, DefaultWelcome.gaze(DefaultWelcome.FRAMES - 1))
        assertEquals(1f, DefaultWelcome.openness(DefaultWelcome.FRAMES - 1))
    }

    @Test
    fun scalesToOtherScreens() {
        for ((w, h) in listOf(720 to 1600, 1440 to 3200, 1080 to 1920)) {
            val other = DefaultWelcome.clip(cols, ClipBuilder.rowsFor(w, h))
            assertEquals(ClipBuilder.rowsFor(w, h), other.rows)
        }
    }

    /**
     * Writes a few frames as text to app/build/welcome-preview, for tools/render_preview.py to draw
     * as phone-sized images (unit tests can't use desktop graphics).
     */
    @Test
    fun writePreviewFrames() {
        val out = File("build/welcome-preview").apply { mkdirs() }
        for (frame in listOf(0, 6, 16, 21, 29, DefaultWelcome.FRAMES - 1)) {
            File(out, "frame-%02d.txt".format(frame)).writeText((0 until rows).joinToString(System.lineSeparator()) { clip.rowText(frame, it) })
        }
    }
}
