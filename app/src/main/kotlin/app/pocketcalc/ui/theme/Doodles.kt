package app.pocketcalc.ui.theme

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import kotlin.random.Random

/** The little drawings scattered over the dark screens' wallpaper, from the design (24 units across). */
private val DOODLES = listOf(
    HEART,
    "M12 9.500c-1-5 4-5 2.500 0 4.500-2 5.500 3 .8 3.500 3 3.500-1.500 6-3.300 1.800-2 4-6 1.200-3-2.200C4 12 6 7.500 12 9.500ZM12 11.500v.5",
    "M8 17c0-3 2-4.500 4-4.500s4.500 1.500 4.500 4.300c0 3-8.500 3.200-8.500.2ZM5 11.500v.6M9.500 7.500v.8M14.500 7.300v.8M19 11v.7",
    "M3 13c2-5 4-5 5 0s4 5 5 0 4-5 6-1",
    "M15 4c-7 1-9 11-1 15.500-9 2-14-8-7-13.500 2-1.600 5-2.400 8-2Z",
    "M5 20c1-6 4-10 8-11l3 3c-1 4-5 7-11 8ZM14 9c0-3 1-5 3-6M16 11c2 0 4-1 5-3M9 14l2 1.500",
    "M12 4v5M12 15v5M4 12h5M15 12h5",
    "M6 17c-4 0-4-5 0-5 0-5 7-6 8-1.500 5-1 6 6 1.500 6.500Z",
    "M12 3.500l2.300 5.400 6 .5-4.600 3.800 1.600 5.900-5.400-3.300-5.200 3.500 1.500-6L3.600 9.600l5.900-.6Z",
    "M12 12c1-2 4-1 3 2s-7 3-7-2 7-8 11-3",
    "M3.500 6.500l17-.5.5 12-17 .8ZM4 7l8.500 6.500L20 6.500",
)

/** One band of the wallpaper, in dp: it repeats every [BAND] down the screen. */
private const val ROW = 68f
private const val ROWS = 6
private const val BAND = ROW * ROWS
private const val COLUMN = 72f

/**
 * The dark screens' wallpaper: faint doodles (hearts, stars, paws, clouds…) scattered over the plum, each turned and
 * sized a little differently. Drawn once into its own layer; [drift] (px, read only while drawing) slides it, so a
 * list can carry it along slower than itself, and it wraps around without a seam.
 */
@Composable
fun DoodleWallpaper(color: Color, modifier: Modifier = Modifier, seed: Int = 1, drift: () -> Float = { 0f }) {
    Spacer(
        modifier
            .fillMaxSize()
            .clipToBounds()
            .graphicsLayer {
                val band = BAND * density
                translationY = ((drift() % band) + band) % band
            }
            .drawWithCache {
                val shapes = DOODLES.map { PathParser().parsePathString(it).toPath().asAndroidPath() }
                val unit = density
                val random = Random(seed)
                val band = Path()
                val placed = android.graphics.Path()
                val matrix = android.graphics.Matrix()
                // One band of doodles in a staggered grid, then the same band again above and below as needed.
                val pattern = android.graphics.Path()
                for (row in 0 until ROWS) {
                    val across = (size.width / unit / COLUMN).toInt() + 2
                    for (col in 0 until across) {
                        val x = (if (row % 2 == 0) 8f else 29f) + col * COLUMN + (random.nextFloat() - 0.5f) * 12f
                        val y = 14f + row * ROW + (random.nextFloat() - 0.5f) * 14f
                        val scale = 0.8f + random.nextFloat() * 0.34f
                        matrix.reset()
                        matrix.setScale(scale * unit, scale * unit)
                        matrix.postRotate(random.nextFloat() * 48f - 24f)
                        matrix.postTranslate(x * unit, y * unit)
                        placed.set(shapes[random.nextInt(shapes.size)])
                        placed.transform(matrix)
                        pattern.addPath(placed)
                    }
                }
                val bandPx = BAND * unit
                var top = -bandPx
                while (top < size.height) {
                    band.asAndroidPath().addPath(pattern, 0f, top)
                    top += bandPx
                }
                val stroke = Stroke(width = 1.45f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round)
                onDrawBehind { drawPath(band, color, style = stroke) }
            },
    )
}

/**
 * A screen's top panel, as in the design: [fill] down to a hand-drawn edge along the bottom, inked in [line].
 * The edge sits 3 dp above the bottom, so its wobble stays inside.
 */
fun Modifier.inkHeader(fill: Color, line: Color = InkCream, seed: Int = 3): Modifier = drawWithCache {
    val y = size.height - 3.dp.toPx()
    val points = Wobble.line(size.width, 22.dp.toPx(), 1.4.dp.toPx(), seed)
    val edge = wobblyLine(points, y)
    val body = wobblyLine(points, y).apply {
        lineTo(size.width, 0f)
        lineTo(0f, 0f)
        close()
    }
    val stroke = Stroke(width = 1.92.dp.toPx(), cap = StrokeCap.Round)
    onDrawBehind {
        drawPath(body, fill)
        drawPath(edge, line, style = stroke)
    }
}

/** A sheet rising from the bottom, as in the design: [fill] below a hand-drawn edge along its top, inked in [line]. */
fun Modifier.inkSheet(fill: Color, line: Color = InkCream, seed: Int = 5): Modifier = drawWithCache {
    val y = 3.dp.toPx()
    val points = Wobble.line(size.width, 22.dp.toPx(), 1.5.dp.toPx(), seed)
    val edge = wobblyLine(points, y)
    val body = wobblyLine(points, y).apply {
        lineTo(size.width, size.height)
        lineTo(0f, size.height)
        close()
    }
    val stroke = Stroke(width = 1.92.dp.toPx(), cap = StrokeCap.Round)
    onDrawBehind {
        drawPath(body, fill)
        drawPath(edge, line, style = stroke)
    }
}

/**
 * A hand-drawn card or sticker: a wobbly rectangle (corners [radius]) filled with [fill] and outlined in [line],
 * the two in register (unlike [inkShape]'s buttons, whose fill sits a little off).
 */
fun Modifier.inkCard(fill: Color, line: Color, radius: Float = 6f, seed: Int = 9, width: Float = 1.8f): Modifier = drawWithCache {
    val shape = wobblyPath(Wobble.closed(size.width, size.height, radius * density, 12.dp.toPx(), 1.2.dp.toPx(), seed))
    val stroke = Stroke(width = width * density, join = StrokeJoin.Round)
    onDrawBehind {
        drawPath(shape, fill)
        drawPath(shape, line, style = stroke)
    }
}
