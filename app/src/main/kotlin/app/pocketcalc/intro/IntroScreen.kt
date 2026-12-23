package app.pocketcalc.intro

import android.app.Activity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlin.random.Random

// Timeline, in milliseconds from the moment the screen appears.
private const val CLIP_IN_MILLIS = 2_500L
private const val NAME_START_MILLIS = 3_000L
private const val NAME_IN_MILLIS = 1_500L
// How long the last frame and the finished name stay up before the app opens.
private const val HOLD_MILLIS = 700L

private const val NAME_ROWS = 16
// Where the name sits, as a fraction of the screen height.
private const val NAME_CENTRE = 0.72f

/** Every visible character of one grid, flying from its own random spot on screen to its cell. */
private class Particles(cols: Int, rows: Int, private val topRow: Int, private val leftCol: Int, cell: (row: Int, col: Int) -> Int) {
    private val indices: IntArray // ramp index per particle
    private val targets: IntArray // row, col pairs
    private val starts: FloatArray // x, y pairs as fractions of the screen

    init {
        val found = ArrayList<Int>()
        for (row in 0 until rows) {
            for (col in 0 until cols) {
                val index = cell(row, col)
                if (index != 0) {
                    found += index
                    found += row
                    found += col
                }
            }
        }
        val count = found.size / 3
        indices = IntArray(count) { found[it * 3] }
        targets = IntArray(count * 2) { found[(it / 2) * 3 + 1 + it % 2] }
        starts = FloatArray(count * 2) { Random.nextFloat() * 1.1f - 0.05f }
    }

    fun draw(canvas: android.graphics.Canvas, painter: AsciiPainter, progress: Float, width: Float, height: Float, cellW: Float, cellH: Float) {
        val ease = 1 - (1 - progress) * (1 - progress) * (1 - progress)
        val baseline = painter.baseline()
        painter.begin(indices.size)
        for (i in indices.indices) {
            val startX = starts[i * 2] * width
            val startY = starts[i * 2 + 1] * height
            val x = startX + ((leftCol + targets[i * 2 + 1]) * cellW - startX) * ease
            val y = startY + ((topRow + targets[i * 2]) * cellH + baseline - startY) * ease
            painter.add(indices[i], x, y)
        }
        painter.flush(canvas)
    }
}

/**
 * The welcome page of the private space, edge to edge with the system bars hidden. Characters fly in
 * and settle into the first frame of [clip], which fills the whole screen (the video unzoomed, its
 * edges extended to the screen's edges) and plays once; the [name] forms on top in the same
 * characters, with a dark outline so it reads over the video. Then [onFinished] opens the app.
 * A tap skips ahead.
 */
@Composable
fun IntroScreen(clip: AsciiClip, name: String, onFinished: () -> Unit) {
    val nameRows = minOf(NAME_ROWS, clip.rows)
    val nameTop = ((clip.rows * NAME_CENTRE).toInt() - nameRows / 2).coerceIn(0, clip.rows - nameRows)
    val nameCells = remember(clip, name) { AsciiText.render(name, clip.cols, nameRows) }
    val nameClip = remember(nameCells) { AsciiClip.of(clip.cols, nameRows, 1, 1, ByteArray(nameCells.size) { nameCells[it].toByte() }) }
    // The video with a dark outline cut around the name, so the name reads once it has formed.
    val behindName = remember(nameCells) {
        val halo = AsciiText.halo(nameCells, clip.cols, nameRows)
        clip.cleared { row, col -> row - nameTop in 0 until nameRows && halo[(row - nameTop) * clip.cols + col] }
    }
    val clipParticles = remember(clip) { Particles(clip.cols, clip.rows, 0, 0) { row, col -> clip.cell(0, row, col) } }
    val nameParticles = remember(nameClip) { Particles(clip.cols, nameRows, nameTop, 0) { row, col -> nameClip.cell(0, row, col) } }

    val elapsed by rememberElapsedMillis()
    val painter = rememberAsciiPainter()

    // One play-through, then the app opens on its own.
    val lastFrame = clip.frameCount - 1
    val endMillis = maxOf(CLIP_IN_MILLIS + clip.frameCount.toLong() * clip.frameMillis, NAME_START_MILLIS + NAME_IN_MILLIS) + HOLD_MILLIS
    val finish by rememberUpdatedState(onFinished)
    val finished = elapsed >= endMillis
    LaunchedEffect(finished) { if (finished) finish() }

    // Truly full screen while it plays: hide the status and navigation bars, restore them after.
    val view = LocalView.current
    DisposableEffect(view) {
        val window = (view.context as? Activity)?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { controller?.show(WindowInsetsCompat.Type.systemBars()) }
    }

    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF050505))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onFinished),
    ) {
        // The clip was built for this screen's shape, so its cells tile the whole canvas.
        val cellW = size.width / clip.cols
        val cellH = size.height / clip.rows
        fitGlyphs(painter.paint, cellW)

        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            val frame = ((elapsed - CLIP_IN_MILLIS).coerceAtLeast(0) / clip.frameMillis).toInt().coerceAtMost(lastFrame)

            when {
                elapsed < CLIP_IN_MILLIS ->
                    clipParticles.draw(native, painter, elapsed.toFloat() / CLIP_IN_MILLIS, size.width, size.height, cellW, cellH)
                elapsed < NAME_START_MILLIS -> painter.drawFrame(native, clip, frame, 0f, 0f, cellW, cellH)
                else -> painter.drawFrame(native, behindName, frame, 0f, 0f, cellW, cellH)
            }

            if (elapsed in NAME_START_MILLIS until NAME_START_MILLIS + NAME_IN_MILLIS) {
                val progress = (elapsed - NAME_START_MILLIS).toFloat() / NAME_IN_MILLIS
                nameParticles.draw(native, painter, progress, size.width, size.height, cellW, cellH)
            } else if (elapsed >= NAME_START_MILLIS + NAME_IN_MILLIS) {
                painter.drawFrame(native, nameClip, 0, 0f, nameTop * cellH, cellW, cellH)
            }
        }
    }
}
