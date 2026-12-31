package app.pocketcalc.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlinx.coroutines.delay

/** Drawings a second for each air. Cartoons run on twelve, so slow things do too; only rain needs more. */
private val Air.beats: Int
    get() = when (this) {
        Air.STILL -> 0
        Air.STARS -> 10
        Air.BEAM, Air.STEAM, Air.TIDE -> 15
        Air.RAIN, Air.PLANE, Air.POP -> 30
        else -> 20
    }

/**
 * The look's weather, faint and behind everything: it draws on its own canvas, only [beats] times a second, never
 * recomposes, and stops with the screen. With "Remove animations" on there's no weather at all.
 */
@Composable
fun Weather(look: Look, modifier: Modifier = Modifier) {
    if (look.air == Air.STILL || LocalCalm.current) return
    val time = remember(look.id) { mutableFloatStateOf(0f) }
    LaunchedEffect(look.id) {
        val beat = 1000L / look.air.beats
        while (true) {
            delay(beat)
            time.floatValue += beat / 1000f
        }
    }
    val props = remember(look.id) { Props(look) }
    // Its own layer, so a beat redraws the weather and nothing else.
    Canvas(modifier.fillMaxSize().clipToBounds().graphicsLayer {}) { weather(look, props, time.floatValue) }
}

/** What a look's weather needs, made once: its doodles as lines, and a path to scribble on. */
internal class Props(look: Look) {
    val scratch = Path()
    val doodles: List<InkLine> = if (look.air == Air.TRACE || look.air == Air.POP) look.doodles.map { InkLine.of(it) } else emptyList()
    val petal: Path = PathParser().parsePathString("M0-7C5-5 5 3 0 7-5 3-5-5 0-7Z").toPath()
    val leaf: Path = PathParser().parsePathString("M0-11C7-6 6 5 0 11-6 5-7-6 0-11ZM0-9V13").toPath()
}

/** A number from 0 to 1 that's always the same for the same [i] and [k]. */
private fun chance(i: Int, k: Int): Float {
    var h = i * 374761393 + k * 668265263
    h = (h xor (h ushr 13)) * 1274126177
    return ((h xor (h ushr 16)) and 0xFFFFFF) / 16777216f
}

private const val TAU = (2 * PI).toFloat()
private fun fract(x: Float) = x - floor(x)
/** 0 at both ends, 1 through the middle; [edge] is how much of each end it takes. */
private fun swell(t: Float, edge: Float) = minOf(t / edge, (1f - t) / edge, 1f).coerceIn(0f, 1f)

/** One frame of [look]'s weather, [t] seconds in: a function of the time alone. */
internal fun DrawScope.weather(look: Look, props: Props, t: Float) {
    when (look.air) {
        Air.STILL -> Unit
        Air.STARS -> stars(look, t)
        Air.RAIN -> rain(look, t)
        Air.STEAM -> steam(look, props, t)
        Air.FIREFLIES -> fireflies(look, t)
        Air.BEAM -> beam(look, props, t)
        Air.PETALS -> falling(look, props.petal, null, if (look.id == 14) Color.White else look.rose, 13, t)
        Air.LEAVES -> falling(look, props.leaf, look.line, look.mint, 9, t)
        Air.BUBBLES -> bubbles(look, t)
        Air.PLANE -> plane(look, props, t)
        Air.TIDE -> tide(look, props, t)
        Air.TRACE -> trace(look, props, t)
        Air.POP -> pops(look, props, t)
    }
}

/** Stars that breathe, and now and then one that falls. */
private fun DrawScope.stars(look: Look, t: Float) {
    val d = density
    for (i in 0 until 34) {
        val at = Offset(chance(i, 1) * size.width, chance(i, 2) * size.height)
        val glow = 0.5f + 0.5f * sin(t * (0.5f + chance(i, 3)) + chance(i, 4) * TAU)
        val r = (0.8f + chance(i, 5) * 1.3f) * d
        drawCircle(look.text, r, at, alpha = 0.15f + 0.5f * glow)
        // The big ones get a drawn cross as they flare.
        if (i % 5 == 0 && glow > 0.55f) {
            val arm = r * 5f * (glow - 0.4f)
            val a = (glow - 0.55f) * 1.1f
            drawLine(look.butter, at - Offset(arm, 0f), at + Offset(arm, 0f), 1.1f * d, StrokeCap.Round, alpha = a)
            drawLine(look.butter, at - Offset(0f, arm * 1.3f), at + Offset(0f, arm * 1.3f), 1.1f * d, StrokeCap.Round, alpha = a)
        }
    }
    val round = floor(t / 13f).toInt()
    val p = (t - round * 13f - 6f) / 1.1f
    if (p in 0f..1f) {
        val from = Offset((0.25f + chance(round, 6) * 0.65f) * size.width, (0.05f + chance(round, 7) * 0.3f) * size.height)
        val way = Offset(-0.5f * size.width, 0.2f * size.height)
        val head = from + way * p
        for (k in 0 until 7) {
            drawLine(look.text, head - way * (0.045f * k), head - way * (0.045f * (k + 1)), (2f - k * 0.22f) * d, StrokeCap.Round, alpha = swell(p, 0.3f) * (0.8f - k * 0.11f))
        }
    }
}

/** Slanting rain, near and far, and rings where it lands. */
private fun DrawScope.rain(look: Look, t: Float) {
    val d = density
    for (i in 0 until 54) {
        val near = chance(i, 1)
        val fall = fract(chance(i, 2) + t * (0.55f + near * 0.5f))
        val long = (9f + near * 15f) * d
        val y = fall * (size.height + long * 2) - long
        val x = chance(i, 3) * size.width * 1.2f - y * 0.12f
        drawLine(look.mint, Offset(x, y), Offset(x - long * 0.12f, y + long), (0.9f + near * 0.7f) * d, StrokeCap.Round, alpha = 0.10f + near * 0.17f)
    }
    for (i in 0 until 9) {
        val every = 1.7f + chance(i, 4)
        val n = floor(t / every + chance(i, 5)).toInt()
        val p = fract(t / every + chance(i, 5))
        if (p > 0.62f) continue
        val q = p / 0.62f
        val at = Offset(chance(i + n * 31, 6) * size.width, (0.5f + chance(i + n * 17, 7) * 0.5f) * size.height)
        val r = (3f + q * 17f) * d
        drawOval(look.mint, Offset(at.x - r, at.y - r * 0.34f), Size(r * 2, r * 0.68f), alpha = (1f - q) * 0.34f, style = Stroke(1.2f * d))
        if (q > 0.25f) {
            val s = r * 0.5f
            drawOval(look.mint, Offset(at.x - s, at.y - s * 0.34f), Size(s * 2, s * 0.68f), alpha = (1f - q) * 0.26f, style = Stroke(1f * d))
        }
    }
}

/** Steam off something hot below the screen, curling as it climbs. */
private fun DrawScope.steam(look: Look, props: Props, t: Float) {
    val d = density
    val steam = mix(look.text, look.rose, 0.35f)
    for (i in 0 until 5) {
        val p = fract(t / 11f + i * 0.2f + chance(i, 1) * 0.08f)
        val x0 = (0.12f + 0.19f * i + chance(i, 2) * 0.06f) * size.width
        val base = size.height * (1.12f - p * 1.05f)
        val path = props.scratch
        path.rewind()
        val steps = 16
        for (k in 0..steps) {
            val f = k / steps.toFloat()
            val y = base - f * 190f * d
            val x = x0 + sin(f * 7.5f + t * 0.7f + i * 1.7f) * (5f + 17f * f) * d + sin(t * 0.3f + i) * 9f * d
            if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        val a = swell(p, 0.3f)
        // Wide and barely there to narrow and barely there: no edge anywhere, so it reads as steam and not as string.
        for (k in 0 until 5) {
            drawPath(path, steam, alpha = 0.018f * a, style = Stroke((34f - k * 6.6f) * d, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/** Fireflies on their own errands, each blinking to its own count. */
private fun DrawScope.fireflies(look: Look, t: Float) {
    val d = density
    for (i in 0 until 17) {
        val slow = 0.10f + chance(i, 1) * 0.13f
        val x = (chance(i, 2) + 0.11f * sin(t * slow * 2.3f + i) + 0.05f * sin(t * slow * 5.1f + i * 2f)) * size.width
        val y = (chance(i, 3) + 0.08f * cos(t * slow * 2.9f + i * 1.3f) + 0.03f * sin(t * slow * 6.3f)) * size.height
        val blink = sin(t * (0.7f + chance(i, 4) * 0.6f) + chance(i, 5) * TAU).coerceAtLeast(0f)
        val lit = blink * blink
        if (lit < 0.03f) continue
        val r = (1.5f + chance(i, 6) * 1.1f) * d
        val at = Offset(x, y)
        drawCircle(look.rose, r * 9f, at, alpha = 0.045f * lit)
        drawCircle(look.rose, r * 5f, at, alpha = 0.08f * lit)
        drawCircle(look.rose, r * 2.5f, at, alpha = 0.18f * lit)
        drawCircle(look.butter, r, at, alpha = 0.95f * lit)
    }
}

/** The projector's light from over your shoulder, dust turning in it. */
private fun DrawScope.beam(look: Look, props: Props, t: Float) {
    val d = density
    val lamp = Offset(size.width * 1.04f, -size.height * 0.03f)
    // Old projectors never hold quite steady.
    val light = mix(look.butter, look.peach, 0.45f)
    val flicker = 1f + 0.10f * sin(t * 9f) * sin(t * 2.3f)
    for (k in 0 until 6) {
        val open = 1f - k * 0.14f
        val path = props.scratch
        path.rewind()
        path.moveTo(lamp.x, lamp.y)
        path.lineTo(-size.width * 0.12f, size.height * (0.56f - 0.30f * open))
        path.lineTo(-size.width * 0.12f, size.height * (0.56f + 0.34f * open))
        path.close()
        drawPath(path, light, alpha = 0.016f * flicker)
    }
    for (i in 0 until 26) {
        val along = fract(chance(i, 1) + t * (0.008f + chance(i, 2) * 0.012f))
        val across = (chance(i, 3) - 0.5f) + 0.07f * sin(t * 0.4f + i)
        val x = lamp.x + (-size.width * 0.12f - lamp.x) * along
        val y = lamp.y + (size.height * (0.58f + across * 0.6f) - lamp.y) * along
        val turn = 0.5f + 0.5f * sin(t * (0.8f + chance(i, 4)) + i * 2f)
        drawCircle(look.butter, (0.7f + chance(i, 5) * 1.3f) * d, Offset(x, y), alpha = swell(along, 0.2f) * (0.10f + 0.40f * turn))
    }
}

/** Petals or leaves coming down, rocking from side to side and turning over. */
private fun DrawScope.falling(look: Look, shape: Path, vein: Color?, color: Color, count: Int, t: Float) {
    val d = density
    for (i in 0 until count) {
        val p = fract(chance(i, 1) + t * (0.026f + chance(i, 2) * 0.022f))
        val rock = sin(t * (0.7f + chance(i, 3) * 0.5f) + i * 2.1f)
        val x = (chance(i, 4) * 1.1f - 0.05f) * size.width + rock * 24f * d
        val y = p * (size.height + 60f * d) - 30f * d
        val s = (0.75f + chance(i, 5) * 0.75f) * d
        // Turning over: seen edge-on for a moment.
        val flat = 0.28f + 0.72f * abs(cos(t * (0.5f + chance(i, 6) * 0.5f) + i))
        translate(x, y) {
            rotate(rock * 38f + chance(i, 7) * 360f, Offset.Zero) {
                scale(s * flat, s, Offset.Zero) {
                    if (color == Color.White) {
                        drawPath(shape, color, alpha = 0.85f)
                        drawPath(shape, look.line, alpha = 0.22f, style = Stroke(1f))
                    } else {
                        drawPath(shape, color, alpha = if (vein != null) 0.38f else 0.24f)
                        if (vein != null) drawPath(shape, vein, alpha = 0.22f, style = Stroke(1.1f, cap = StrokeCap.Round))
                    }
                }
            }
        }
    }
}

/** Suds going up, wobbling, and popping near the top. */
private fun DrawScope.bubbles(look: Look, t: Float) {
    val d = density
    for (i in 0 until 15) {
        val p = fract(chance(i, 1) + t * (0.035f + chance(i, 2) * 0.03f))
        val r = (6f + chance(i, 3) * 15f) * d
        val end = 0.62f + chance(i, 4) * 0.36f
        val at = Offset(chance(i, 5) * size.width + sin(t * 0.8f + i * 1.9f) * 14f * d, size.height * 1.05f - p * size.height * 1.05f)
        if (p < end) {
            val squash = 1f + 0.05f * sin(t * 2.6f + i)
            drawOval(Color.White, Offset(at.x - r * squash, at.y - r / squash), Size(r * 2 * squash, r * 2 / squash), alpha = 0.32f)
            drawOval(look.line, Offset(at.x - r * squash, at.y - r / squash), Size(r * 2 * squash, r * 2 / squash), alpha = 0.30f, style = Stroke(1.2f * d))
            drawArc(Color.White, 190f, 62f, false, Offset(at.x - r * 0.68f, at.y - r * 0.68f), Size(r * 1.36f, r * 1.36f), alpha = 0.95f, style = Stroke(1.8f * d, cap = StrokeCap.Round))
        } else if (p < end + 0.016f) {
            val q = (p - end) / 0.016f
            for (k in 0 until 7) {
                val a = k * TAU / 7f + i
                val u = Offset(cos(a), sin(a))
                drawLine(look.line, at + u * (r * (0.9f + 0.25f * q)), at + u * (r * (1.1f + 0.5f * q)), 1.4f * d, StrokeCap.Round, alpha = 0.5f * (1f - q))
            }
        }
    }
}

/** Every so often an air-mail plane crosses, looping once, its dotted trail fading behind it. */
private fun DrawScope.plane(look: Look, props: Props, t: Float) {
    val d = density
    val every = 17f
    val n = floor(t / every).toInt()
    val s = (t - n * every - 2f) / 9f
    if (s !in 0f..1.25f) return
    val high = (0.18f + chance(n, 1) * 0.45f) * size.height
    val way = if (n % 2 == 0) 1f else -1f
    fun at(q: Float): Offset {
        // Straight, one loop in the middle, straight on.
        val loop = ((q - 0.42f) / 0.2f).coerceIn(0f, 1f)
        val run = q - 0.2f * loop * 0.85f
        val a = loop * TAU
        val x = (-0.12f + run * 1.5f) * size.width + sin(a) * 42f * d
        val y = high + sin(q * 5f) * 16f * d - (1f - cos(a)) * 36f * d
        return Offset(if (way > 0) x else size.width - x, y)
    }
    val head = s.coerceAtMost(1f)
    val dots = 46
    for (k in 1..dots) {
        val q = head - k * 0.0105f
        if (q < 0f) break
        val fade = (1f - k / dots.toFloat()) * (1f - ((s - 1f) / 0.25f).coerceIn(0f, 1f))
        if (k % 2 == 0) drawCircle(look.line, 1.25f * d, at(q), alpha = 0.42f * fade)
    }
    if (s > 1f) return
    val here = at(head)
    val ahead = at(head + 0.004f)
    val turn = kotlin.math.atan2(ahead.y - here.y, ahead.x - here.x) * 180f / PI.toFloat()
    val body = props.scratch
    body.rewind()
    // A folded paper plane, nose to the right.
    body.moveTo(13f, 0f); body.lineTo(-11f, -9f); body.lineTo(-6f, 0f); body.lineTo(-11f, 9f); body.close()
    body.moveTo(13f, 0f); body.lineTo(-6f, 0f)
    translate(here.x, here.y) {
        rotate(turn, Offset.Zero) {
            scale(d, d, Offset.Zero) {
                drawPath(body, look.glass)
                drawPath(body, look.line, alpha = 0.85f, style = Stroke(1.5f, join = StrokeJoin.Round, cap = StrokeCap.Round))
            }
        }
    }
}

/** The sea coming up the beach along the bottom, and going back. */
private fun DrawScope.tide(look: Look, props: Props, t: Float) {
    val d = density
    for (k in 0 until 3) {
        val up = (74f - k * 24f + 15f * sin(t * 0.55f - k * 0.7f)) * d
        val path = props.scratch
        path.rewind()
        path.moveTo(0f, size.height)
        var x = 0f
        while (x <= size.width + 12f * d) {
            val y = size.height - up + (sin(x / (31f * d) + t * 0.8f + k * 1.9f) * 5f + sin(x / (13f * d) - t * 0.5f + k) * 1.8f) * d
            path.lineTo(x, y)
            x += 6f * d
        }
        path.lineTo(size.width + 12f * d, size.height)
        path.close()
        drawPath(path, look.mint, alpha = 0.13f)
        drawPath(path, Color.White, alpha = 0.75f, style = Stroke(1.7f * d, join = StrokeJoin.Round))
    }
}

/** Someone still drawing: one doodle at a time appears line by line, stays a while, and is rubbed out. */
private fun DrawScope.trace(look: Look, props: Props, t: Float) {
    val d = density
    val stroke = Stroke(1.35f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    for (i in 0 until 4) {
        val every = 9f
        val s = t / every + i * 0.25f
        val n = floor(s).toInt() * 4 + i
        val p = s - floor(s)
        val line = props.doodles[(chance(n, 1) * props.doodles.size).toInt().coerceAtMost(props.doodles.size - 1)]
        val drawn = (p / 0.36f).coerceIn(0f, 1f)
        val gone = ((p - 0.82f) / 0.18f).coerceIn(0f, 1f)
        val big = (1.7f + chance(n, 2) * 0.9f) * d
        val x = (0.06f + chance(n, 3) * 0.72f) * size.width
        // Each of the four keeps to its own stretch of the page, so they never land on each other.
        val y = (0.14f + i * 0.2f + chance(n, 4) * 0.1f) * size.height
        val color = if (n % 3 == 0) look.rose else if (n % 3 == 1) look.line else look.mint
        translate(x, y) {
            rotate(chance(n, 5) * 30f - 15f, Offset.Zero) {
                scale(big, big, Offset.Zero) { line.draw(this, drawn, color.copy(alpha = 0.32f * (1f - gone)), stroke) }
            }
        }
    }
}

/** A doodle bursts in like a sound effect, shakes, and is gone. */
private fun DrawScope.pops(look: Look, props: Props, t: Float) {
    val d = density
    val every = 3.4f
    val n = floor(t / every).toInt()
    val p = t / every - n
    if (p > 0.72f) return
    val q = p / 0.72f
    val grow = if (q < 0.16f) 1.25f * (q / 0.16f) else if (q < 0.26f) 1.25f - 0.25f * ((q - 0.16f) / 0.1f) else 1f
    val a = 1f - ((q - 0.8f) / 0.2f).coerceIn(0f, 1f)
    val line = props.doodles[(chance(n, 1) * props.doodles.size).toInt().coerceAtMost(props.doodles.size - 1)]
    val at = Offset((0.14f + chance(n, 2) * 0.72f) * size.width, (0.16f + chance(n, 3) * 0.7f) * size.height)
    val s = (2f + chance(n, 4)) * d * grow
    // Speed lines, for the moment it lands.
    if (q < 0.3f) for (k in 0 until 12) {
        val ang = k * TAU / 12f + 0.2f
        val u = Offset(cos(ang), sin(ang))
        val r = (34f + 46f * (q / 0.3f)) * d
        drawLine(look.rose, at + u * r, at + u * (r + (13f - 9f * (q / 0.3f)) * d), 2.2f * d, StrokeCap.Round, alpha = 0.6f * (1f - q / 0.3f))
    }
    translate(at.x, at.y) {
        rotate(chance(n, 5) * 34f - 17f, Offset.Zero) {
            scale(s, s, Offset.Zero) {
                translate(-12f, -12f) { line.draw(this, 1f, look.line.copy(alpha = 0.32f * a), Stroke(1.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
            }
        }
    }
}
