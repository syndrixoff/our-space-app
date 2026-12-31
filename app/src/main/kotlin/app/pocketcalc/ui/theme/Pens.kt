package app.pocketcalc.ui.theme

import androidx.compose.foundation.background
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.dp

/**
 * What everything is drawn with: buttons, cards, bubbles, headers and sheets. Any pen goes with any look. [INK] is the
 * design's own and is drawn by the original code, untouched; the rest are here.
 */
enum class Pen(val label: String, val about: String) {
    INK("Ink", "The original"),
    CHALK("Chalk", "Dusty, a bit broken"),
    FELT("Felt", "Cut out and stitched"),
    PAPER("Cut paper", "Scissors, no outline"),
    COMIC("Comic", "Thick, with a shadow"),
    BIRO("Biro", "Went over it twice"),
    NIB("Nib", "Thin, then wide"),
}

private fun Color.sameInk(other: Color) = red == other.red && green == other.green && blue == other.blue

/** Draws a filled shape and its outline in one pen. [ink] redraws the outline after a tap, as the original does. */
internal typealias Drawn = DrawScope.(ink: Ink?) -> Unit

/** Draws a panel, filled in the colour given, with its hand-drawn edge. */
internal typealias Edge = DrawScope.(fill: Color) -> Unit

/**
 * A wobbly rectangle [w] × [h] px with corners [r], in [pen]. [line] is the outline's colour: when it isn't the look's
 * own ink (a field with a mistake in it, say) even the pens that draw no outline show it.
 */
internal fun CacheDrawScope.penned(pen: Pen, w: Float, h: Float, r: Float, seed: Int, fill: Color, line: Color): Drawn {
    val d = density
    // Smaller things get a calmer hand, or a round button stops being round.
    val small = minOf(w, h) < 40f * d
    return when (pen) {
        Pen.PAPER -> {
            // Scissors go straight between turns: the same points, joined by straight cuts.
            val points = Wobble.closed(w, h, r, (if (small) 9f else 15f) * d, 0.9f * d, seed)
            cut(polygon(points), fill, line)
        }
        Pen.BIRO -> biro(
            wobblyPath(Wobble.closed(w, h, r, 12f * d, 0.8f * d, seed)),
            wobblyPath(Wobble.closed(w, h, r, 26f * d, 1.9f * d, seed + 1)),
            fill, line, w, h,
        )
        Pen.FELT -> {
            val inset = (if (small) 3.4f else 4.4f) * d
            felt(
                wobblyPath(Wobble.closed(w, h, r, 14f * d, 0.7f * d, seed)),
                wobblyPath(Wobble.closed(w - inset * 2, h - inset * 2, (r - inset).coerceAtLeast(2f * d), 16f * d, 0.5f * d, seed + 1), inset, inset),
                fill, line,
            )
        }
        else -> {
            val step = (if (pen == Pen.COMIC) 16f else 10f) * d
            plain(pen, wobblyPath(Wobble.closed(w, h, r, step, (if (pen == Pen.COMIC) 0.7f else 1.1f) * d, seed)), fill, line)
        }
    }
}

/** The pens that need only the shape itself. */
private fun CacheDrawScope.plain(pen: Pen, body: Path, fill: Color, line: Color): Drawn = when (pen) {
    Pen.CHALK -> chalk(body, fill, line)
    Pen.COMIC -> comic(body, fill, line)
    Pen.NIB -> nib(body, fill, line)
    else -> inked(body, fill, line)
}

private fun CacheDrawScope.inked(body: Path, fill: Color, line: Color): Drawn {
    val outline = InkLine(body)
    val stroke = Stroke(INK_WIDTH.dp.toPx(), join = StrokeJoin.Round)
    return { ink ->
        drawPath(body, fill)
        outline.draw(this, ink?.drawn(0) ?: 1f, line, stroke)
    }
}

/** A soft wide pass under a broken hard one: the board shows through. */
private fun CacheDrawScope.chalk(body: Path, fill: Color, line: Color): Drawn {
    val outline = InkLine(body)
    val d = density
    val dust = Stroke(4.2f * d, join = StrokeJoin.Round, cap = StrokeCap.Round)
    val hard = Stroke(1.9f * d, join = StrokeJoin.Round, pathEffect = grain(d))
    return { ink ->
        val drawn = ink?.drawn(0) ?: 1f
        drawPath(body, fill)
        outline.draw(this, drawn, line.copy(alpha = line.alpha * 0.16f), dust)
        outline.draw(this, drawn, line.copy(alpha = line.alpha * 0.92f), hard)
    }
}

private fun grain(d: Float) = PathEffect.dashPathEffect(
    floatArrayOf(17f * d, 1.1f * d, 6f * d, 0.8f * d, 26f * d, 1.6f * d, 3f * d, 1f * d, 11f * d, 0.7f * d),
)

/** A piece of felt: its cut edge showing below, and running stitches just inside. */
private fun CacheDrawScope.felt(body: Path, seam: Path, fill: Color, line: Color): Drawn {
    val stitches = InkLine(seam)
    val d = density
    val thread = Stroke(1.6f * d, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f * d, 4.6f * d)))
    val edge = mix(fill, Color.Black, 0.24f)
    val seamColor = mix(fill.copy(alpha = 1f), line.copy(alpha = 1f), 0.62f)
    return { ink ->
        translate(0f, 2.2f * d) { drawPath(body, edge) }
        drawPath(body, fill)
        stitches.draw(this, ink?.drawn(0) ?: 1f, seamColor, thread)
    }
}

/** Cut from coloured paper and laid on the page: a shadow, a lit edge, no outline. */
private fun CacheDrawScope.cut(body: Path, fill: Color, line: Color): Drawn {
    val d = density
    val own = line.sameInk(InkCream)
    val outline = InkLine(body)
    val hair = Stroke((if (own) 1f else 1.8f) * d, join = StrokeJoin.Round)
    val lit = if (own) Color.White.copy(alpha = 0.34f) else line
    return { ink ->
        translate(0.8f * d, 1.4f * d) { drawPath(body, Color.Black, alpha = 0.13f) }
        translate(1.8f * d, 3.4f * d) { drawPath(body, Color.Black, alpha = 0.12f) }
        drawPath(body, fill)
        outline.draw(this, ink?.drawn(0) ?: 1f, lit, hair)
    }
}

/** A thick line and a hard shadow, both printed. */
private fun CacheDrawScope.comic(body: Path, fill: Color, line: Color): Drawn {
    val outline = InkLine(body)
    val d = density
    val stroke = Stroke(2.7f * d, join = StrokeJoin.Round)
    // On dark paper the shadow stays black: a cream one would shout louder than the button.
    val shade = if (Looks.now.light) line.copy(alpha = 1f) else Color.Black.copy(alpha = 0.55f)
    return { ink ->
        translate(3f * d, 3.4f * d) { drawPath(body, shade) }
        drawPath(body, fill)
        outline.draw(this, ink?.drawn(0) ?: 1f, line, stroke)
    }
}

/** Gone over twice, the second time in a hurry, with a little shading in the corner. */
private fun CacheDrawScope.biro(body: Path, again: Path, fill: Color, line: Color, w: Float, h: Float): Drawn {
    val first = InkLine(body)
    val second = InkLine(again)
    val d = density
    val thin = Stroke(1.25f * d, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val reach = minOf(h * 0.5f, 26f * d)
    val hatch = Path().apply {
        var x = reach * 0.34f
        while (x < reach) {
            moveTo(w - x, h + 1f)
            lineTo(w + 1f, h - x)
            x += 4.2f * d
        }
    }
    return { ink ->
        drawPath(body, fill)
        clipPath(body) { drawPath(hatch, line, alpha = 0.4f * line.alpha, style = thin) }
        first.draw(this, ink?.drawn(0) ?: 1f, line, thin)
        second.draw(this, ink?.drawn(1) ?: 1f, line.copy(alpha = line.alpha * 0.75f), thin)
    }
}

/** A broad nib held at an angle: the line swells one way and thins the other. */
private fun CacheDrawScope.nib(body: Path, fill: Color, line: Color): Drawn {
    val outline = InkLine(body)
    val d = density
    val thin = Stroke(0.95f * d, cap = StrokeCap.Round, join = StrokeJoin.Round)
    return { ink ->
        val drawn = ink?.drawn(0) ?: 1f
        drawPath(body, fill)
        for (i in 0..4) translate((i - 2) * 0.42f * d, (2 - i) * 0.42f * d) { outline.draw(this, drawn, line, thin) }
    }
}

private fun polygon(points: FloatArray) = Path().apply {
    moveTo(points[0], points[1])
    for (i in 2 until points.size step 2) lineTo(points[i], points[i + 1])
    close()
}

/**
 * The long edge of a header, a sheet or the bottom bar: [body] is the panel, [edge] its hand-drawn line. [down] is 1 for
 * an edge along the bottom (a header), -1 along the top (a sheet).
 */
internal fun CacheDrawScope.pennedEdge(pen: Pen, body: Path, edge: Path, line: Color, down: Float, width: Float): Edge {
    val d = density
    val plain = Stroke(width, cap = StrokeCap.Round)
    return when (pen) {
        Pen.INK -> {
            val drawn: Edge = { fill ->
                drawPath(body, fill)
                drawPath(edge, line, style = plain)
            }
            drawn
        }
        Pen.CHALK -> {
            val dust = Stroke(4.6f * d, cap = StrokeCap.Round)
            val hard = Stroke(2f * d, pathEffect = grain(d))
            val drawn: Edge = { fill ->
                drawPath(body, fill)
                drawPath(edge, line, alpha = 0.16f, style = dust)
                drawPath(edge, line, alpha = 0.9f, style = hard)
            }
            drawn
        }
        Pen.FELT -> {
            val thread = Stroke(1.7f * d, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f * d, 5f * d)))
            val drawn: Edge = { fill ->
                translate(0f, 2.4f * d * down) { drawPath(body, mix(fill, Color.Black, 0.24f)) }
                drawPath(body, fill)
                translate(0f, -5.5f * d * down) { drawPath(edge, mix(fill, line, 0.6f), style = thread) }
            }
            drawn
        }
        Pen.PAPER -> {
            val lit = Stroke(1f * d)
            val drawn: Edge = { fill ->
                translate(0f, 1.6f * d * down) { drawPath(body, Color.Black, alpha = 0.12f) }
                translate(0f, 4f * d * down) { drawPath(body, Color.Black, alpha = 0.09f) }
                drawPath(body, fill)
                drawPath(edge, Color.White, alpha = 0.34f, style = lit)
            }
            drawn
        }
        Pen.COMIC -> {
            val thick = Stroke(3.2f * d, cap = StrokeCap.Round)
            val drawn: Edge = { fill ->
                drawPath(body, fill)
                drawPath(edge, line, style = thick)
                translate(0f, 4.6f * d * -down) { drawPath(edge, line, alpha = 0.9f, style = Stroke(1.1f * d)) }
            }
            drawn
        }
        Pen.BIRO -> {
            val thin = Stroke(1.25f * d, cap = StrokeCap.Round)
            val drawn: Edge = { fill ->
                drawPath(body, fill)
                drawPath(edge, line, style = thin)
                translate(0f, 1.9f * d * -down) { drawPath(edge, line, alpha = 0.7f, style = thin) }
            }
            drawn
        }
        Pen.NIB -> {
            val thin = Stroke(0.95f * d, cap = StrokeCap.Round)
            val drawn: Edge = { fill ->
                drawPath(body, fill)
                for (i in 0..4) translate((i - 2) * 0.42f * d, (2 - i) * 0.42f * d) { drawPath(edge, line, style = thin) }
            }
            drawn
        }
    }
}

/**
 * A message bubble: [shape] filled with [fill], as it always was with [Pen.INK] (the design's bubbles have no outline),
 * and with its pen's outline or shadow otherwise. Clips its content to the shape either way.
 */
fun Modifier.penBubble(shape: Shape, fill: Color): Modifier {
    val pen = Looks.hand
    if (pen == Pen.INK) return clip(shape).background(fill)
    val line = InkCream
    return drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        val body = Path().apply {
            when (outline) {
                is Outline.Rounded -> addRoundRect(outline.roundRect)
                is Outline.Rectangle -> addRect(outline.rect)
                is Outline.Generic -> addPath(outline.path)
            }
        }
        val d = density
        val draw = when (pen) {
            Pen.PAPER -> cut(body, fill, line)
            Pen.FELT -> felt(body, inset(outline, 4.2f * d) ?: body, fill, line)
            Pen.BIRO -> biro(body, Path().apply { addPath(body, Offset(1.3f * d, -1.1f * d)) }, fill, line, size.width, size.height)
            else -> plain(pen, body, fill, line)
        }
        onDrawBehind { draw(null) }
    }.clip(shape)
}

/** The same rounded outline, [by] px further in. */
private fun inset(outline: Outline, by: Float): Path? {
    val r = (outline as? Outline.Rounded)?.roundRect ?: return null
    fun c(k: androidx.compose.ui.geometry.CornerRadius) =
        androidx.compose.ui.geometry.CornerRadius((k.x - by).coerceAtLeast(by * 0.6f), (k.y - by).coerceAtLeast(by * 0.6f))
    return Path().apply {
        addRoundRect(
            RoundRect(
                r.left + by, r.top + by, r.right - by, r.bottom - by,
                c(r.topLeftCornerRadius), c(r.topRightCornerRadius), c(r.bottomRightCornerRadius), c(r.bottomLeftCornerRadius),
            ),
        )
    }
}
