package app.pocketcalc.intro

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas

/** Character cell aspect: 8 wide by 12 tall, as in the prototype. */
internal const val CELL_ASPECT = 12f / 8f

/** The full window size in pixels, system bars included: the area a full-screen clip must cover. */
internal fun screenSizePx(context: Context): Pair<Int, Int> {
    val windowManager = context.getSystemService(WindowManager::class.java)
    if (Build.VERSION.SDK_INT >= 30) return windowManager.currentWindowMetrics.bounds.let { it.width() to it.height() }
    val metrics = DisplayMetrics()
    @Suppress("DEPRECATION")
    windowManager.defaultDisplay.getRealMetrics(metrics)
    return metrics.widthPixels to metrics.heightPixels
}

/** Light grey characters on near-black, as in the prototype. */
internal val BRIGHT = android.graphics.Color.rgb(240, 240, 240)

/** Draws with the bold monospace paint every ASCII frame uses, in [color]. */
@Composable
internal fun rememberAsciiPainter(color: Int = BRIGHT): AsciiPainter = remember(color) {
    AsciiPainter(
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            this.color = color
        },
    )
}

/** Sizes [paint] so one glyph advance is exactly [cellW], keeping text rows aligned with per-character drawing. */
internal fun fitGlyphs(paint: Paint, cellW: Float) {
    paint.textSize = 100f
    paint.textSize = 100f * cellW / paint.measureText("@")
}

/** Milliseconds since this composable appeared, updated every frame. */
@Composable
internal fun rememberElapsedMillis(): MutableLongState {
    val elapsed = remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        val start = withFrameMillis { it }
        while (true) withFrameMillis { elapsed.longValue = it - start }
    }
    return elapsed
}

/** Loops [clip] as the welcome page will show it, scaled down to the available space. Used to preview a picked video. */
@Composable
fun WelcomePlayer(clip: AsciiClip, modifier: Modifier = Modifier) {
    val elapsed by rememberElapsedMillis()
    val painter = rememberAsciiPainter()
    Canvas(modifier) {
        val cellW = minOf(size.width / clip.cols, size.height / (clip.rows * CELL_ASPECT))
        val cellH = cellW * CELL_ASPECT
        fitGlyphs(painter.paint, cellW)
        val frame = ((elapsed / clip.frameMillis) % clip.frameCount).toInt()
        drawIntoCanvas {
            painter.drawFrame(it.nativeCanvas, clip, frame, (size.width - clip.cols * cellW) / 2, (size.height - clip.rows * cellH) / 2, cellW, cellH)
        }
    }
}
