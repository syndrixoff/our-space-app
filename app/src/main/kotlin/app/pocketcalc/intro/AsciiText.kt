package app.pocketcalc.intro

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import java.nio.ByteBuffer

/** Turns text into a grid of ramp indices, so a name can be drawn in the same ASCII style as the clip. */
object AsciiText {
    // Pixels per character cell when rasterizing: the same 8×12 cell aspect the clip uses.
    private const val CELL_PX_W = 8
    private const val CELL_PX_H = 12

    /** Renders [text] centred in a [cols]×[rows] grid. Any script the system font covers works, Tamil included. */
    fun render(text: String, cols: Int, rows: Int): IntArray {
        val width = cols * CELL_PX_W
        val height = rows * CELL_PX_H
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8)
        try {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.DEFAULT_BOLD
                textAlign = Paint.Align.CENTER
                textSize = height * 0.8f
            }
            val measured = paint.measureText(text)
            if (measured > width * 0.9f) paint.textSize *= width * 0.9f / measured
            val metrics = paint.fontMetrics
            Canvas(bitmap).drawText(text, width / 2f, height / 2f - (metrics.ascent + metrics.descent) / 2, paint)

            val alpha = ByteArray(bitmap.rowBytes * height)
            bitmap.copyPixelsToBuffer(ByteBuffer.wrap(alpha))
            return cellsFromCoverage(alpha, bitmap.rowBytes, CELL_PX_W, CELL_PX_H, cols, rows)
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * Every cell within [radius] of a non-blank cell: the dark outline cleared around the name
     * so it stays readable on top of the video.
     */
    fun halo(cells: IntArray, cols: Int, rows: Int, radius: Int = 1): BooleanArray = BooleanArray(cols * rows) { index ->
        val row = index / cols
        val col = index % cols
        (maxOf(0, row - radius)..minOf(rows - 1, row + radius)).any { r ->
            (maxOf(0, col - radius)..minOf(cols - 1, col + radius)).any { c -> cells[r * cols + c] != 0 }
        }
    }

    /** Averages each cell's pixel coverage (0–255) and maps it onto the ramp, as the clip converter does. */
    fun cellsFromCoverage(alpha: ByteArray, stride: Int, cellW: Int, cellH: Int, cols: Int, rows: Int): IntArray {
        val top = AsciiClip.RAMP.length - 1
        return IntArray(cols * rows) { index ->
            val row = index / cols
            val col = index % cols
            var sum = 0
            for (y in row * cellH until (row + 1) * cellH) {
                for (x in col * cellW until (col + 1) * cellW) sum += alpha[y * stride + x].toInt() and 0xFF
            }
            (sum.toFloat() / (cellW * cellH * 255) * top).toInt().coerceIn(0, top)
        }
    }
}
