package app.pocketcalc.intro

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipBuilderTest {
    private fun frame(width: Int, height: Int, value: (x: Int, y: Int) -> Int) =
        GrayFrame(width, height, ByteArray(width * height) { i -> value(i % width, i / width).toByte() })

    private fun cells(clip: AsciiClip) = buildList {
        for (f in 0 until clip.frameCount) for (r in 0 until clip.rows) for (c in 0 until clip.cols) add(clip.cell(f, r, c))
    }

    @Test
    fun gridCoversAPhoneScreen() {
        // 1080x2400 with 120 columns of 8x12 cells needs 178 rows; the bundled clip is built the same way.
        assertEquals(178, ClipBuilder.rowsFor(1080, 2400))
        assertEquals(60, ClipBuilder.rowsFor(1200, 900))
    }

    @Test
    fun fitGridShowsTheWholeFrame() {
        // The upright sample is 848x480: full screen width, 45 rows, well inside the 178-row screen.
        assertEquals(120 to 45, ClipBuilder.fitGrid(848, 480, 120, 178))
        // A 9:16 phone video also fits by width.
        assertEquals(120 to 142, ClipBuilder.fitGrid(1080, 1920, 120, 178))
        // Something taller than the screen fits by height instead, narrower than the screen.
        assertEquals(53 to 178, ClipBuilder.fitGrid(100, 500, 120, 178))
    }

    @Test
    fun fullScreenKeepsTheWholeVideoAndFillsThePageWithItsBackground() {
        // A wide frame: left half dark (a person), right half bright (the wall behind).
        val wide = frame(848, 480) { x, _ -> if (x < 424) 0 else 255 }
        val clip = ClipBuilder.fullScreen(listOf(wide), cols = 120, rows = 178)
        assertEquals(120 to 178, clip.cols to clip.rows)
        val bright = AsciiClip.RAMP.length - 1
        // Inside the video, nothing is cut or zoomed: the split is where it was.
        assertEquals(0, clip.cell(0, 89, 0))
        assertEquals(bright, clip.cell(0, 89, 119))
        // Far above and below, the page is the wall: the dark half doesn't smear outwards.
        for (row in listOf(0, 177)) for (col in listOf(0, 59, 119)) assertEquals(bright, clip.cell(0, row, col))
        // Right next to the video the dark edge fades into the wall instead of stopping at a hard line.
        assertTrue(clip.cell(0, 65, 0) in 1 until bright)
    }

    @Test
    fun fullScreenFillsSidesForVideosTallerThanTheScreen() {
        val tall = frame(100, 500) { _, y -> if (y < 250) 0 else 255 }
        val clip = ClipBuilder.fullScreen(listOf(tall), cols = 120, rows = 178)
        assertEquals(120 to 178, clip.cols to clip.rows)
        // The video (cols 33..85) keeps its dark top; the sides are filled with the bright background.
        assertEquals(0, clip.cell(0, 10, 60))
        assertEquals(AsciiClip.RAMP.length - 1, clip.cell(0, 10, 0))
        assertEquals(AsciiClip.RAMP.length - 1, clip.cell(0, 170, 119))
    }

    @Test
    fun wideVideosAreCroppedToTheCentre() {
        // 300x100 frame. The centre 100x100 is half black, half white; the outer thirds are mid-grey.
        // A 12x8 grid of 8x12 cells is square, so only the centre square should survive the crop.
        val wide = frame(300, 100) { x, _ ->
            when (x) {
                in 100 until 150 -> 0
                in 150 until 200 -> 255
                else -> 128
            }
        }
        val clip = ClipBuilder.build(listOf(wide), cols = 12, rows = 8)
        assertEquals(setOf(0, AsciiClip.RAMP.length - 1), cells(clip).toSet())
        assertEquals(0, clip.cell(0, 0, 0))
        assertEquals(AsciiClip.RAMP.length - 1, clip.cell(0, 7, 11))
    }

    @Test
    fun tallVideosAreCroppedToTheCentre() {
        // 100x300 frame with the middle band split top black / bottom white; grid is square again.
        val tall = frame(100, 300) { _, y ->
            when (y) {
                in 100 until 150 -> 0
                in 150 until 200 -> 255
                else -> 128
            }
        }
        val clip = ClipBuilder.build(listOf(tall), cols = 12, rows = 8)
        assertEquals(setOf(0, AsciiClip.RAMP.length - 1), cells(clip).toSet())
    }

    @Test
    fun lowResolutionSourcesStillFillEveryCell() {
        // Fewer pixels than cells: each cell still samples at least one pixel.
        val tiny = frame(4, 4) { x, y -> (x + y) * 30 }
        val clip = ClipBuilder.build(listOf(tiny), cols = 10, rows = 15)
        assertEquals(150, cells(clip).size)
        assertTrue(cells(clip).toSet().size > 1)
    }

    @Test
    fun rotationsMoveCornersCorrectly() {
        // 3x2 image with pixel value = index: row0 = 0 1 2, row1 = 3 4 5.
        val image = GrayFrame(3, 2, byteArrayOf(0, 1, 2, 3, 4, 5))
        val clockwise = image.rotated(1)
        assertEquals(2, clockwise.width)
        assertArrayEquals(byteArrayOf(3, 0, 4, 1, 5, 2), clockwise.pixels)
        assertArrayEquals(byteArrayOf(5, 4, 3, 2, 1, 0), image.rotated(2).pixels)
        assertArrayEquals(byteArrayOf(2, 5, 1, 4, 0, 3), image.rotated(-1).pixels)
        assertArrayEquals(image.pixels, image.rotated(4).pixels)
    }

    @Test
    fun encodedClipsRoundTrip() {
        val frames = listOf(frame(64, 96) { x, y -> (x * 4 + y) % 256 }, frame(64, 96) { x, _ -> x * 3 })
        val clip = ClipBuilder.build(frames, cols = 20, rows = 20)
        val copy = AsciiClip.parse(clip.encode())
        assertEquals(clip.cols, copy.cols)
        assertEquals(clip.rows, copy.rows)
        assertEquals(clip.frameCount, copy.frameCount)
        for (f in 0 until clip.frameCount) for (r in 0 until clip.rows) assertEquals(clip.rowText(f, r), copy.rowText(f, r))
    }

    @Test
    fun rejectsEmptyOrMismatchedFrames() {
        assertThrows(IllegalArgumentException::class.java) { ClipBuilder.build(emptyList(), 10, 10) }
        val a = frame(10, 10) { _, _ -> 0 }
        val b = frame(12, 10) { _, _ -> 0 }
        assertThrows(IllegalArgumentException::class.java) { ClipBuilder.build(listOf(a, b), 10, 10) }
    }
}
