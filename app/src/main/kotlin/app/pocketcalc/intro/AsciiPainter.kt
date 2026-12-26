package app.pocketcalc.intro

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.text.TextRunShaper
import android.os.Build
import kotlin.math.max

/**
 * Draws thousands of ramp characters per frame.
 *
 * On Android 12+ the ramp is shaped once into glyph IDs and every frame is a single `drawGlyphs`
 * call, with no text layout at all: a full screen of characters (~21,000) stays smooth. Older
 * phones fall back to `drawText`: whole rows for still frames, a thinned-out set for flying ones.
 */
internal class AsciiPainter(val paint: Paint) {
    private val glyphIds = IntArray(AsciiClip.RAMP.length)
    private val font: android.graphics.fonts.Font? = if (Build.VERSION.SDK_INT >= 31) shapeRamp() else null
    private var batch = IntArray(0)
    private var positions = FloatArray(0)
    private var count = 0

    private fun shapeRamp(): android.graphics.fonts.Font? {
        if (Build.VERSION.SDK_INT < 31) return null
        val ramp = AsciiClip.RAMP
        val shaped = TextRunShaper.shapeTextRun(ramp, 0, ramp.length, 0, ramp.length, 0f, 0f, false, paint)
        if (shaped.glyphCount() != ramp.length) return null
        val first = shaped.getFont(0)
        // One drawGlyphs call needs every glyph from the same font file.
        if ((1 until ramp.length).any { shaped.getFont(it) != first }) return null
        for (i in ramp.indices) glyphIds[i] = shaped.getGlyphId(i)
        return first
    }

    /** Distance from a cell's top to the text baseline, for the paint's current size. */
    fun baseline(): Float = -paint.fontMetrics.ascent

    /** Draws one frame of [clip] as a grid of [cellW]×[cellH] cells from ([left], [top]). */
    fun drawFrame(canvas: Canvas, clip: AsciiClip, frame: Int, left: Float, top: Float, cellW: Float, cellH: Float) {
        val baseline = baseline()
        if (font == null) {
            for (row in 0 until clip.rows) canvas.drawText(clip.rowText(frame, row), left, top + row * cellH + baseline, paint)
            return
        }
        begin(clip.cols * clip.rows)
        for (row in 0 until clip.rows) {
            val y = top + row * cellH + baseline
            for (col in 0 until clip.cols) {
                val index = clip.cell(frame, row, col)
                if (index != 0) add(index, left + col * cellW, y)
            }
        }
        flush(canvas)
    }

    fun begin(capacity: Int) {
        if (batch.size < capacity) {
            batch = IntArray(capacity)
            positions = FloatArray(capacity * 2)
        }
        count = 0
    }

    /** Queues ramp character [rampIndex] with its baseline at ([x], [y]). */
    fun add(rampIndex: Int, x: Float, y: Float) {
        batch[count] = rampIndex
        positions[count * 2] = x
        positions[count * 2 + 1] = y
        count++
    }

    fun flush(canvas: Canvas) {
        val shapedFont = font
        if (shapedFont != null && Build.VERSION.SDK_INT >= 31) {
            for (i in 0 until count) batch[i] = glyphIds[batch[i]]
            canvas.drawGlyphs(batch, 0, positions, 0, count, shapedFont, paint)
        } else {
            val stride = max(1, count / FALLBACK_GLYPHS)
            for (i in 0 until count step stride) canvas.drawText(AsciiClip.RAMP, batch[i], batch[i] + 1, positions[i * 2], positions[i * 2 + 1], paint)
        }
        count = 0
    }

    private companion object {
        // drawText per glyph is slow; older phones draw at most this many flying characters.
        const val FALLBACK_GLYPHS = 3_000
    }
}
