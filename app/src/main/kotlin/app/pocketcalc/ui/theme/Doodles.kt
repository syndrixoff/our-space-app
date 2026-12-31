package app.pocketcalc.ui.theme

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

/** Something worked out once and drawn as often as asked. */
internal typealias Drawing = DrawScope.() -> Unit

/** One band of the wallpaper, in dp: it repeats every [BAND] down the screen. */
private const val ROW = 68f
private const val ROWS = 6
private const val BAND = ROW * ROWS
private const val COLUMN = 72f

/**
 * The wallpaper: the look's own doodles scattered over its paper, each turned and sized a little differently. Drawn once
 * into its own layer; [drift] (px, read only while drawing) slides it, so a list can carry it along slower than itself,
 * and it wraps around without a seam. The paper underneath stays put, and so does the look's weather over it.
 */
@Composable
fun DoodleWallpaper(color: Color, modifier: Modifier = Modifier, seed: Int = 1, drift: () -> Float = { 0f }) {
    val look = Looks.now
    if (look.ground != Ground.PLAIN) {
        Spacer(
            modifier.fillMaxSize().clipToBounds().kept().drawWithCache {
                val paper = paper(look)
                onDrawBehind { paper() }
            },
        )
    }
    Spacer(
        modifier
            .fillMaxSize()
            .clipToBounds()
            .then(if (look.id == 0) Modifier else Modifier.oneBandTaller())
            .graphicsLayer {
                val band = BAND * density
                translationY = ((drift() % band) + band) % band
                // Weather redraws over this many times a second: keep the doodles as a picture instead of drawing them again.
                if (look.id != 0) compositingStrategy = CompositingStrategy.Offscreen
            }
            .drawWithCache {
                val doodles = doodles(look, color, seed)
                onDrawBehind { doodles() }
            },
    )
    Weather(look)
}

/** Drawn once and kept as a picture on the graphics chip, until its size or look changes. */
private fun Modifier.kept(): Modifier = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }

/**
 * Reaches one [BAND] further up than its place. A kept picture ends at its own edges, so without this a drifting wallpaper
 * would run out at the top.
 */
private fun Modifier.oneBandTaller(): Modifier = layout { measurable, constraints ->
    val band = (BAND * density).roundToInt()
    val height = constraints.maxHeight + band
    val tall = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
    layout(constraints.maxWidth, constraints.maxHeight) { tall.place(0, -band) }
}

/** [look]'s doodles scattered over the whole of this space: most in [color], one in six in the look's tint. */
internal fun CacheDrawScope.doodles(look: Look, color: Color, seed: Int, unit: Float = density): Drawing {
    val shapes = look.doodles.map { PathParser().parsePathString(it).toPath().asAndroidPath() }
    val random = Random(seed)
    val band = Path()
    val tinted = Path()
    val placed = android.graphics.Path()
    val matrix = android.graphics.Matrix()
    // One band of doodles in a staggered grid, then the same band again above and below as needed.
    val pattern = android.graphics.Path()
    val tints = android.graphics.Path()
    var last = -1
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
            var pick = random.nextInt(shapes.size)
            // The first look keeps the wallpaper it has always had; the others never show the same thing twice running.
            if (look.id != 0 && pick == last) pick = (pick + 1) % shapes.size
            last = pick
            placed.set(shapes[pick])
            placed.transform(matrix)
            if (look.doodleTint != null && (row * 7 + col * 3) % 6 == 1) tints.addPath(placed) else pattern.addPath(placed)
        }
    }
    val bandPx = BAND * unit
    var top = -bandPx
    while (top < size.height) {
        band.asAndroidPath().addPath(pattern, 0f, top)
        tinted.asAndroidPath().addPath(tints, 0f, top)
        top += bandPx
    }
    val stroke = Stroke(width = 1.45f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val tint = look.doodleTint
    return {
        drawPath(band, color, style = stroke)
        if (tint != null) drawPath(tinted, tint, style = stroke)
    }
}

/**
 * One kolam centred at ([cx], [cy]): dots in a diamond (1, 3, 5, 3, 1), and the looping line. The line is the curve through
 * the middles of the gaps between neighbouring dots: at the diamond's edge, where there's no neighbour, it turns back
 * round the dot, and that turning is what makes the loops.
 */
private fun kolam(loops: Path, dots: Path, cx: Float, cy: Float, pitch: Float, u: Float) {
    fun inside(i: Int, j: Int) = abs(i) + abs(j) <= 2
    val half = pitch / 2f
    for (i in -2..2) for (j in -2..2) {
        if (!inside(i, j)) continue
        val x = cx + i * pitch
        val y = cy + j * pitch
        dots.addOval(Rect(x - 1.8f * u, y - 1.8f * u, x + 1.8f * u, y + 1.8f * u))
        // Round each dot, quarter by quarter. A gap with a neighbour is crossed on the slant; one without is rounded off.
        for (q in 0..3) {
            val ax = intArrayOf(1, 0, -1, 0)[q]
            val ay = intArrayOf(0, 1, 0, -1)[q]
            val bx = -ay
            val by = ax
            val openA = inside(i + ax, j + ay)
            val openB = inside(i + bx, j + by)
            // Where the line meets this side and the next: on the shared gap, or bulging out past it at the edge.
            val ra = if (openA) half else half * 0.96f
            val rb = if (openB) half else half * 0.96f
            val x0 = x + ax * ra
            val y0 = y + ay * ra
            val x1 = x + bx * rb
            val y1 = y + by * rb
            // Leaving an open gap the line runs at 45 degrees; leaving a closed one it runs along the edge.
            val s = half * 0.56f
            val c0x = if (openA) x0 + (bx - ax) * s * 0.62f else x0 + bx * s
            val c0y = if (openA) y0 + (by - ay) * s * 0.62f else y0 + by * s
            val c1x = if (openB) x1 + (ax - bx) * s * 0.62f else x1 + ax * s
            val c1y = if (openB) y1 + (ay - by) * s * 0.62f else y1 + ay * s
            loops.moveTo(x0, y0)
            loops.cubicTo(c0x, c0y, c1x, c1y, x1, y1)
        }
    }
}

/** [look]'s paper, under the doodles. Drawn once per size. */
internal fun CacheDrawScope.paper(look: Look, unit: Float = density): Drawing {
    val u = unit
    val w = size.width
    val h = size.height
    val ink = look.groundInk
    return when (look.ground) {
        Ground.PLAIN -> {
            val drawing: Drawing = {}
            drawing
        }
        // The screen's curtains, half drawn: folds of uneven width.
        Ground.CURTAIN -> {
            val random = Random(41)
            val folds = Path()
            val seams = Path()
            var x = 0f
            while (x < w) {
                val wide = (15f + random.nextFloat() * 17f) * u
                val lean = (random.nextFloat() - 0.5f) * 7f * u
                folds.moveTo(x, 0f)
                folds.cubicTo(x + lean, h * 0.33f, x - lean, h * 0.66f, x + lean * 0.4f, h)
                folds.lineTo(x + wide * 0.5f + lean * 0.4f, h)
                folds.cubicTo(x + wide * 0.5f - lean, h * 0.66f, x + wide * 0.62f + lean, h * 0.33f, x + wide * 0.5f, 0f)
                folds.close()
                seams.moveTo(x, 0f)
                seams.cubicTo(x + lean, h * 0.33f, x - lean, h * 0.66f, x + lean * 0.4f, h)
                x += wide * 1.35f
            }
            val drawing: Drawing = {
                drawPath(folds, ink, alpha = 0.75f)
                drawPath(seams, Color.Black, alpha = 0.12f, style = Stroke(1.2f * u))
            }
            drawing
        }
        // A school notebook: blue lines, the red margin, punched holes.
        Ground.RULED -> {
            val lines = Path()
            var y = 34f * u
            var i = 0
            while (y < h) {
                val points = Wobble.line(w, 90f * u, 0.35f * u, 60 + i++)
                lines.addPath(wobblyLine(points, y))
                y += 34f * u
            }
            val drawing: Drawing = {
                drawPath(lines, ink, style = Stroke(1.1f * u))
                drawLine(look.rose, Offset(37f * u, 0f), Offset(37.8f * u, h), 1.1f * u, alpha = 0.42f)
                drawLine(look.rose, Offset(40f * u, 0f), Offset(40.4f * u, h), 0.9f * u, alpha = 0.28f)
                for (hole in floatArrayOf(0.14f, 0.5f, 0.86f)) {
                    drawCircle(mix(look.night, look.line, 0.13f), 7f * u, Offset(16f * u, h * hole))
                    drawArc(look.line, 200f, 120f, false, Offset(9f * u, h * hole - 7f * u), Size(14f * u, 14f * u), alpha = 0.28f, style = Stroke(1.2f * u))
                }
            }
            drawing
        }
        // Newsprint dots, thick in one corner and thinning out across the page.
        Ground.HALFTONE -> {
            val dots = Path()
            val step = 9.5f * u
            var row = 0
            var y = 0f
            while (y < h + step) {
                var x = if (row % 2 == 0) 0f else step / 2f
                while (x < w + step) {
                    val corner = 1f - ((w - x) / w * 0.75f + y / h * 1.05f)
                    val other = 1f - (x / w * 0.9f + (h - y) / h * 1.5f)
                    val r = maxOf(corner, other) * 4.4f * u
                    if (r > 0.45f * u) dots.addOval(Rect(x - r, y - r, x + r, y + r))
                    x += step
                }
                y += step * 0.5f
                row++
            }
            val drawing: Drawing = {
                drawPath(dots, ink, alpha = 0.62f)
            }
            drawing
        }
        // Kolams, as drawn at the door each morning: a diamond of dots, and a line that loops round every one of them.
        Ground.KOLAM -> {
            val dots = Path()
            val loops = Path()
            val pitch = 25f * u
            // Each diamond is five dots across; they sit in a brick pattern, with bare floor between.
            val wide = pitch * 7.4f
            val tall = pitch * 3.55f
            var row = 0
            var cy = pitch * 1.6f
            while (cy < h + tall) {
                var cx = if (row % 2 == 0) wide * 0.5f else 0f
                while (cx < w + wide) {
                    kolam(loops, dots, cx, cy, pitch, u)
                    cx += wide
                }
                cy += tall
                row++
            }
            val drawing: Drawing = {
                drawPath(loops, ink, alpha = 0.125f, style = Stroke(1.6f * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
                drawPath(dots, ink, alpha = 0.22f)
            }
            drawing
        }
        // The checked cloth.
        Ground.GINGHAM -> {
            val drawing: Drawing = {
                val step = 34f * u
                var x = 0f
                while (x < w) { drawRect(ink, Offset(x, 0f), Size(step / 2f, h), alpha = 0.42f); x += step }
                var y = 0f
                while (y < h) { drawRect(ink, Offset(0f, y), Size(w, step / 2f), alpha = 0.42f); y += step }
            }
            drawing
        }
        // The red and blue edge of an air letter, down both sides.
        Ground.AIRMAIL -> {
            val red = Path()
            val blue = Path()
            val wide = 6.5f * u
            val step = 17f * u
            for (side in 0..1) {
                val x = if (side == 0) 0f else w - wide
                var y = -step
                var i = 0
                while (y < h + step) {
                    val p = if (i++ % 2 == 0) red else blue
                    p.moveTo(x, y + 6f * u); p.lineTo(x + wide, y); p.lineTo(x + wide, y + 10f * u); p.lineTo(x, y + 16f * u); p.close()
                    y += step
                }
            }
            val drawing: Drawing = {
                drawPath(red, ink, alpha = 0.72f)
                drawPath(blue, look.mint, alpha = 0.72f)
            }
            drawing
        }
        // Ripples in wet sand.
        Ground.WAVES -> {
            val lines = Path()
            val random = Random(17)
            var y = 20f * u
            while (y < h) {
                var x = -random.nextFloat() * 60f * u
                while (x < w) {
                    val long = (34f + random.nextFloat() * 70f) * u
                    val humps = (long / (17f * u)).toInt().coerceAtLeast(1)
                    lines.moveTo(x, y)
                    for (k in 0 until humps) {
                        val a = x + long * k / humps
                        val b = x + long * (k + 1) / humps
                        lines.quadraticBezierTo((a + b) / 2f, y + (if (k % 2 == 0) -4.5f else 4.5f) * u, b, y)
                    }
                    x += long + (22f + random.nextFloat() * 46f) * u
                }
                y += 25.5f * u
            }
            val drawing: Drawing = {
                drawPath(lines, ink, style = Stroke(1.6f * u, cap = StrokeCap.Round))
            }
            drawing
        }
        // Where the duster went over yesterday's lesson.
        Ground.SMUDGES -> {
            val random = Random(23)
            val swipes = List(9) {
                val y = random.nextFloat() * h
                val x = random.nextFloat() * w * 0.7f - w * 0.2f
                val long = (0.5f + random.nextFloat() * 0.5f) * w
                Path().apply { moveTo(x, y); quadraticBezierTo(x + long / 2f, y - (30f + random.nextFloat() * 60f) * u, x + long, y + random.nextFloat() * 30f * u) }
            }
            val drawing: Drawing = {
                for (swipe in swipes) {
                    drawPath(swipe, ink, alpha = 0.014f, style = Stroke(46f * u, cap = StrokeCap.Butt))
                    drawPath(swipe, ink, alpha = 0.012f, style = Stroke(32f * u, cap = StrokeCap.Butt))
                    drawPath(swipe, ink, alpha = 0.012f, style = Stroke(12f * u, cap = StrokeCap.Butt))
                }
            }
            drawing
        }
    }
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
    val draw = pennedEdge(Looks.hand, body, edge, line, 1f, 1.92.dp.toPx())
    onDrawBehind { draw(fill) }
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
    val draw = pennedEdge(Looks.hand, body, edge, line, -1f, 1.92.dp.toPx())
    onDrawBehind { draw(fill) }
}

/**
 * A hand-drawn card or sticker: a wobbly rectangle (corners [radius]) filled with [fill] and outlined in [line],
 * the two in register (unlike [inkShape]'s buttons, whose fill sits a little off).
 */
fun Modifier.inkCard(fill: Color, line: Color, radius: Float = 6f, seed: Int = 9, width: Float = 1.8f): Modifier = drawWithCache {
    val pen = Looks.hand
    if (pen != Pen.INK) {
        val draw = penned(pen, size.width, size.height, radius * density, seed, fill, line)
        return@drawWithCache onDrawBehind { draw(null) }
    }
    val shape = wobblyPath(Wobble.closed(size.width, size.height, radius * density, 12.dp.toPx(), 1.2.dp.toPx(), seed))
    val stroke = Stroke(width = width * density, join = StrokeJoin.Round)
    onDrawBehind {
        drawPath(shape, fill)
        drawPath(shape, line, style = stroke)
    }
}
