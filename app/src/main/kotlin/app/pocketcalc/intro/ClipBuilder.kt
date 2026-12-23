package app.pocketcalc.intro

import kotlin.math.abs
import kotlin.math.roundToInt

/** A grayscale video frame, one byte per pixel (0 = black). */
class GrayFrame(val width: Int, val height: Int, val pixels: ByteArray) {
    init {
        require(width > 0 && height > 0 && pixels.size == width * height) { "invalid frame" }
    }

    /** Rotates clockwise by [quarterTurns] × 90°. */
    fun rotated(quarterTurns: Int): GrayFrame = when (Math.floorMod(quarterTurns, 4)) {
        0 -> this
        1 -> GrayFrame(height, width, ByteArray(pixels.size) { i -> pixels[(height - 1 - i % height) * width + i / height] })
        2 -> GrayFrame(width, height, ByteArray(pixels.size) { i -> pixels[pixels.size - 1 - i] })
        else -> GrayFrame(height, width, ByteArray(pixels.size) { i -> pixels[(i % height) * width + (width - 1 - i / height)] })
    }
}

/**
 * Turns video frames into an [AsciiClip], following the Samp/ascii_eyes.py prototype: average each
 * character cell's pixels, fix one contrast range (5th–95th percentile) for the whole clip so it
 * doesn't flicker, then quantize onto the ramp.
 */
object ClipBuilder {
    /** Characters across the screen. */
    const val SCREEN_COLS = 120
    private const val CELL_W = 8f
    private const val CELL_H = 12f
    // Beyond the video, its edge carries on for this many cells, fading into the background, blurred
    // sideways by 1 cell per 2 travelled. Past that it's the background itself.
    private const val BLEND = 6
    private const val SPREAD_PER = 1
    private const val SPREAD_OVER = 2
    // The background is the brighter end of the video's border: the wall, sky or bed behind the people.
    private const val BACKGROUND_PERCENTILE = 75f

    /** Rows of 8×12 cells that make a [cols]-wide grid cover a [width]×[height] screen. */
    fun rowsFor(width: Int, height: Int, cols: Int = SCREEN_COLS): Int =
        (cols * height.toFloat() / width * CELL_W / CELL_H).roundToInt().coerceAtLeast(1)

    /** The largest grid that shows a [width]×[height] frame whole, with nothing cut off, inside [maxCols]×[maxRows]. */
    fun fitGrid(width: Int, height: Int, maxCols: Int, maxRows: Int): Pair<Int, Int> {
        val rowsPerCol = height.toFloat() / width * CELL_W / CELL_H
        val rowsAtFullWidth = (maxCols * rowsPerCol).roundToInt().coerceAtLeast(1)
        if (rowsAtFullWidth <= maxRows) return maxCols to rowsAtFullWidth
        return (maxRows / rowsPerCol).roundToInt().coerceIn(1, maxCols) to maxRows
    }

    /**
     * A clip that fills a whole [cols]×[rows] screen grid without zooming or stretching the video.
     * The whole video sits in the middle at its own shape, with the same contrast the prototype gives
     * it, so a bright wall comes out as `%` and `@`. Around it the page is filled with the video's own
     * background: the wall at each edge carries on outwards (its `%` and brighter `@` patches), while
     * darker things at the edge, like hair, give way to the background instead of smearing. It blends
     * in from the video's edge over a few cells so there is no hard line.
     */
    fun fullScreen(frames: List<GrayFrame>, cols: Int, rows: Int, frameMillis: Int = 100): AsciiClip {
        val width = checkFrames(frames)
        val (fitCols, fitRows) = fitGrid(width, frames[0].height, cols, rows)
        val inner = cellLevels(frames, fitCols, fitRows)
        val background = percentile(borderLevels(inner, frames.size, fitCols, fitRows), BACKGROUND_PERCENTILE)
        // Each edge's own brightness, averaged over the clip: brighter wall patches (`@`) carry on outwards,
        // while anything darker than the background (hair, clothes) gives way to it.
        fun edgeAverage(count: Int, cell: (frame: Int, i: Int) -> Float) =
            FloatArray(count) { i -> maxOf(background, (0 until frames.size).sumOf { cell(it, i).toDouble() }.toFloat() / frames.size) }
        val innerSize = fitRows * fitCols
        val topFill = edgeAverage(fitCols) { f, c -> inner[f * innerSize + c] }
        val bottomFill = edgeAverage(fitCols) { f, c -> inner[f * innerSize + (fitRows - 1) * fitCols + c] }
        val leftFill = edgeAverage(fitRows) { f, r -> inner[f * innerSize + r * fitCols] }
        val rightFill = edgeAverage(fitRows) { f, r -> inner[f * innerSize + r * fitCols + fitCols - 1] }
        val top = (rows - fitRows) / 2
        val left = (cols - fitCols) / 2

        val levels = FloatArray(frames.size * rows * cols)
        for (f in frames.indices) {
            val base = f * innerSize
            fun at(row: Int, col: Int) = inner[base + row * fitCols + col]
            for (row in 0 until rows) {
                for (col in 0 until cols) {
                    val r = row - top
                    val c = col - left
                    val edgeRow = r.coerceIn(0, fitRows - 1)
                    val edgeCol = c.coerceIn(0, fitCols - 1)
                    val rowsAway = abs(r - edgeRow)
                    val colsAway = abs(c - edgeCol)
                    val away = maxOf(rowsAway, colsAway)
                    val fill = when {
                        rowsAway >= colsAway && r < 0 -> topFill[edgeCol]
                        rowsAway >= colsAway -> bottomFill[edgeCol]
                        c < 0 -> leftFill[edgeRow]
                        else -> rightFill[edgeRow]
                    }
                    levels[(f * rows + row) * cols + col] = when {
                        away == 0 -> at(r, c)
                        away > BLEND -> fill
                        else -> {
                            // The nearest edge of the video, blurred along that edge, faded towards the background.
                            val radius = away * SPREAD_PER / SPREAD_OVER
                            var sum = 0f
                            var count = 0
                            if (rowsAway >= colsAway) {
                                for (x in maxOf(0, edgeCol - radius)..minOf(fitCols - 1, edgeCol + radius)) { sum += at(edgeRow, x); count++ }
                            } else {
                                for (y in maxOf(0, edgeRow - radius)..minOf(fitRows - 1, edgeRow + radius)) { sum += at(y, edgeCol); count++ }
                            }
                            val keep = (BLEND - away).toFloat() / BLEND
                            fill + (sum / count - fill) * keep
                        }
                    }
                }
            }
        }
        // Contrast from the video alone, as in the prototype; the filled page follows the same mapping.
        return AsciiClip.of(cols, rows, frames.size, frameMillis, quantize(levels, contrastFrom = inner))
    }

    /** Every cell along the edges of each frame of an [cols]×[rows] grid: where the background shows. */
    private fun borderLevels(levels: FloatArray, frames: Int, cols: Int, rows: Int): FloatArray {
        val border = ArrayList<Float>()
        for (f in 0 until frames) {
            val base = f * rows * cols
            for (col in 0 until cols) {
                border += levels[base + col]
                border += levels[base + (rows - 1) * cols + col]
            }
            for (row in 1 until rows - 1) {
                border += levels[base + row * cols]
                border += levels[base + row * cols + cols - 1]
            }
        }
        return border.toFloatArray()
    }

    /** A clip of exactly [cols]×[rows], cropping the centre of each frame to that shape if needed. */
    fun build(frames: List<GrayFrame>, cols: Int, rows: Int, frameMillis: Int = 100): AsciiClip {
        checkFrames(frames)
        return AsciiClip.of(cols, rows, frames.size, frameMillis, quantize(cellLevels(frames, cols, rows)))
    }

    private fun checkFrames(frames: List<GrayFrame>): Int {
        require(frames.isNotEmpty()) { "no frames" }
        val width = frames[0].width
        val height = frames[0].height
        require(frames.all { it.width == width && it.height == height }) { "frames differ in size" }
        return width
    }

    /** The average brightness (0–255) of each cell of a [cols]×[rows] grid over the centre of each frame, cropped to the grid's shape. */
    private fun cellLevels(frames: List<GrayFrame>, cols: Int, rows: Int): FloatArray {
        require(cols > 0 && rows > 0) { "empty grid" }
        val width = frames[0].width
        val height = frames[0].height
        val gridAspect = rows * CELL_H / (cols * CELL_W)
        val cropW: Int
        val cropH: Int
        if (height.toFloat() / width > gridAspect) {
            cropW = width
            cropH = (width * gridAspect).roundToInt().coerceIn(1, height)
        } else {
            cropW = (height / gridAspect).roundToInt().coerceIn(1, width)
            cropH = height
        }
        val xs = cellBounds((width - cropW) / 2, cropW, cols)
        val ys = cellBounds((height - cropH) / 2, cropH, rows)

        val levels = FloatArray(frames.size * rows * cols)
        for ((f, frame) in frames.withIndex()) {
            for (row in 0 until rows) {
                for (col in 0 until cols) {
                    var sum = 0
                    for (y in ys[row * 2] until ys[row * 2 + 1]) {
                        for (x in xs[col * 2] until xs[col * 2 + 1]) sum += frame.pixels[y * width + x].toInt() and 0xFF
                    }
                    val area = (ys[row * 2 + 1] - ys[row * 2]) * (xs[col * 2 + 1] - xs[col * 2])
                    levels[(f * rows + row) * cols + col] = sum.toFloat() / area
                }
            }
        }
        return levels
    }

    /** Fixes one contrast range for the whole clip (5th–95th percentile of [contrastFrom]) and maps each level onto the ramp. */
    private fun quantize(levels: FloatArray, contrastFrom: FloatArray = levels): ByteArray {
        val low = percentile(contrastFrom, 5f)
        val high = maxOf(percentile(contrastFrom, 95f), low + 1f)
        val top = AsciiClip.RAMP.length - 1
        return ByteArray(levels.size) { i -> (((levels[i] - low) / (high - low)).coerceIn(0f, 1f) * top).toInt().toByte() }
    }

    /** Start/end pixel of each of [count] cells across [length] pixels from [origin]; every cell gets at least one pixel. */
    private fun cellBounds(origin: Int, length: Int, count: Int): IntArray {
        val bounds = IntArray(count * 2)
        for (i in 0 until count) {
            val start = minOf(origin + i * length / count, origin + length - 1)
            bounds[i * 2] = start
            bounds[i * 2 + 1] = maxOf(start + 1, origin + (i + 1) * length / count)
        }
        return bounds
    }

    /** Percentile over 0–255 values via a histogram: exact enough here, and no sort of every cell. */
    private fun percentile(values: FloatArray, percent: Float): Float {
        val histogram = IntArray(256)
        for (v in values) histogram[v.toInt().coerceIn(0, 255)]++
        val target = percent / 100f * (values.size - 1)
        var seen = 0
        for (level in 0 until 256) {
            seen += histogram[level]
            if (seen > target) return level.toFloat()
        }
        return 255f
    }
}
