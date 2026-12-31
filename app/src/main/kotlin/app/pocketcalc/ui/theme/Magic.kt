package app.pocketcalc.ui.theme

import android.graphics.Paint
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.nativeCanvas
import app.pocketcalc.together.MagicQueue
import app.pocketcalc.together.WordMagic
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/** The moments playing over the chat, one after another (MagicQueue). Nothing plays with animations off. */
@Stable
class MagicState {
    internal var now by mutableStateOf<Pair<WordMagic, Long>?>(null)
    private val queue = MagicQueue()
    private var count = 0L

    fun play(magic: WordMagic) {
        if (queue.add(magic)) now = magic to ++count
    }

    internal fun done() {
        now = queue.next()?.let { it to ++count }
    }
}

private val WordMagic.ms: Int
    get() = when (this) {
        WordMagic.NIGHT, WordMagic.MORNING -> 3_600
        WordMagic.PARTY -> 3_200
        else -> 2_600
    }

/**
 * Draws [state]'s moment over everything, letting touches through. Each is a function of the time alone, so it costs
 * nothing between moments and one redraw a frame (no recomposition) during one.
 */
@Composable
fun MagicLayer(state: MagicState, modifier: Modifier = Modifier) {
    val (magic, id) = state.now ?: return
    if (LocalCalm.current) {
        LaunchedEffect(id) { state.done() }
        return
    }
    val clock = remember(id) { Animatable(0f) }
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER } }
    LaunchedEffect(id) {
        clock.animateTo(1f, tween(magic.ms, easing = LinearEasing))
        state.done()
    }
    Canvas(modifier) {
        val t = clock.value
        val random = Random(id * 7919)
        when (magic) {
            WordMagic.LOVE -> love(t, random, paint)
            WordMagic.KISS -> kisses(t, random, paint)
            WordMagic.HUG -> hug(t, random, paint)
            WordMagic.LAUGH -> laugh(t, random, paint)
            WordMagic.NIGHT -> night(t, random, paint)
            WordMagic.MORNING -> morning(t)
            WordMagic.PARTY -> party(t, random)
        }
    }
}

private val HEARTS = listOf("❤️", "💕", "💗", "💖", "🩷", "💞")
private val CONFETTI = listOf(Color(0xFFFF7F98), Color(0xFFFFD27A), Color(0xFF7FD6CE), Color(0xFFFFF3EA), Color(0xFFB69CFF))

/** 0 → 1 between [from] and [to]. */
private fun part(t: Float, from: Float, to: Float) = ((t - from) / (to - from)).coerceIn(0f, 1f)
private fun smooth(t: Float) = t * t * (3 - 2 * t)
/** In over the first [edge], out over the last. */
private fun fade(t: Float, edge: Float = 0.2f) = minOf(t / edge, (1 - t) / edge, 1f).coerceIn(0f, 1f)
/** 0 → 1, overshooting like a spring. */
private fun pop(t: Float) = if (t <= 0f) 0f else 1f - exp(-6f * t) * kotlin.math.cos(t * 14f)

private fun DrawScope.emoji(text: String, x: Float, y: Float, size: Float, alpha: Float, turn: Float, paint: Paint, squash: Float = 1f) {
    if (alpha <= 0f || size <= 0f) return
    paint.textSize = size
    paint.alpha = (alpha * 255).toInt().coerceIn(0, 255)
    rotate(turn, Offset(x, y)) {
        scale(1f / squash, squash, Offset(x, y)) {
            drawContext.canvas.nativeCanvas.drawText(text, x, y + size * 0.35f, paint)
        }
    }
}

/** Hearts drift up through the whole screen, swaying, the near ones bigger and quicker. */
private fun DrawScope.love(t: Float, random: Random, paint: Paint) {
    repeat(22) {
        val x = random.nextFloat()
        val near = random.nextFloat()
        val start = random.nextFloat() * 0.42f
        val phase = random.nextFloat() * 6.28f
        val heart = HEARTS[random.nextInt(HEARTS.size)]
        val p = part(t, start, start + 0.58f - near * 0.1f)
        if (p <= 0f || p >= 1f) return@repeat
        val sway = sin(phase + p * 7f) * size.width * 0.05f
        emoji(heart, x * size.width + sway, size.height * (1.05f - p * 1.1f), (20f + near * 30f) * density, fade(p) * (0.6f + near * 0.4f), sin(phase + p * 5f) * 14f, paint)
    }
}

/** Kisses stamped here and there, each pressing on and fading. */
private fun DrawScope.kisses(t: Float, random: Random, paint: Paint) {
    repeat(9) { i ->
        val x = 0.12f + random.nextFloat() * 0.76f
        val y = 0.14f + random.nextFloat() * 0.62f
        val turn = random.nextFloat() * 60f - 30f
        val big = 44f + random.nextFloat() * 34f
        val p = part(t, i * 0.07f, i * 0.07f + 0.4f)
        if (p <= 0f || p >= 1f) return@repeat
        val press = 1f + (1f - part(p, 0f, 0.22f)).pow(2) * 1.1f
        emoji("💋", x * size.width, y * size.height, big * density * press, part(p, 0f, 0.15f) * (1f - part(p, 0.6f, 1f)), turn, paint)
    }
}

/** Two bunnies run in from the sides, squeeze in the middle, and hearts fly out. */
private fun DrawScope.hug(t: Float, random: Random, paint: Paint) {
    val run = part(t, 0f, 0.34f)
    val out = 1f - part(t, 0.86f, 1f)
    val body = 76f * density
    val hop = abs(sin(run * PI.toFloat() * 3)) * 26f * density * (1 - run)
    val squeeze = part(t, 0.34f, 0.72f)
    val squash = if (squeeze in 0.001f..0.999f) 1f + 0.16f * sin(squeeze * PI.toFloat() * 4) * (1 - squeeze) else 1f
    val apart = (1 - smooth(run)) * size.width * 0.62f + body * 0.36f
    val y = size.height * 0.42f
    emoji("🐰", size.width / 2 - apart, y - hop, body, out, 8f * run, paint, squash)
    emoji("🐰", size.width / 2 + apart, y - hop, body, out, -8f * run, paint, squash)
    val fly = part(t, 0.36f, 0.95f)
    if (fly > 0f) repeat(12) {
        val angle = random.nextFloat() * 6.28f
        val far = (0.16f + random.nextFloat() * 0.26f) * size.width * (1 - (1 - fly).pow(3))
        val heart = HEARTS[random.nextInt(HEARTS.size)]
        emoji(heart, size.width / 2 + kotlin.math.cos(angle) * far, y - body * 0.5f + sin(angle) * far - fly * 60f * density, 26f * density, 1f - part(fly, 0.5f, 1f), 0f, paint)
    }
}

/** Laughing faces bounce in along the bottom, rolling. */
private fun DrawScope.laugh(t: Float, random: Random, paint: Paint) {
    repeat(9) { i ->
        val x = (i + 0.2f + random.nextFloat() * 0.6f) / 9f
        val start = random.nextFloat() * 0.3f
        val height = 0.22f + random.nextFloat() * 0.32f
        val spin = random.nextFloat() * 60f - 30f
        val p = part(t, start, start + 0.7f)
        if (p <= 0f || p >= 1f) return@repeat
        // Three bounces, each lower than the last.
        val bounce = abs(sin(p * PI.toFloat() * 3)) * (1 - p)
        emoji(if (i % 2 == 0) "😂" else "🤣", x * size.width, size.height * (0.8f - bounce * height * 1.5f), (34f + (i % 3) * 9f) * density, fade(p, 0.12f), spin * sin(p * 12f), paint)
    }
}

/** Dusk falls a little, stars come out and twinkle, and a moon crosses. */
private fun DrawScope.night(t: Float, random: Random, paint: Paint) {
    val dusk = fade(t, 0.25f)
    drawRect(Color(0xFF0B0A24), alpha = 0.5f * dusk)
    repeat(46) {
        val at = Offset(random.nextFloat() * size.width, random.nextFloat() * size.height * 0.75f)
        val phase = random.nextFloat() * 6.28f
        val r = (0.8f + random.nextFloat() * 1.8f) * density
        drawCircle(Color(0xFFFFF3EA), r, at, alpha = dusk * (0.45f + 0.55f * abs(sin(phase + t * 9f))))
    }
    val across = smooth(t)
    val moon = Offset(size.width * (0.14f + 0.72f * across), size.height * (0.36f - 0.2f * sin(across * PI.toFloat())))
    val halo = 130f * density
    drawCircle(Brush.radialGradient(listOf(Color(0x59FFE9B0), Color(0x00FFE9B0)), moon, halo), halo, moon, alpha = dusk)
    emoji("🌙", moon.x, moon.y, 72f * density, dusk, -12f + 24f * across, paint)
    repeat(3) { i ->
        val p = part(t, 0.3f + i * 0.12f, 0.8f + i * 0.06f)
        emoji("💤", moon.x + (30f + i * 16f) * density, moon.y + (40f - p * 90f) * density, (16f + i * 6f) * density, fade(p) * 0.9f, 0f, paint)
    }
}

/** The sun comes up from the bottom edge, its rays turning, and warms the screen. */
private fun DrawScope.morning(t: Float) {
    val glow = fade(t, 0.3f)
    val up = smooth(part(t, 0f, 0.5f))
    val sun = Offset(size.width / 2, size.height * (1.12f - 0.34f * up))
    drawRect(Color(0xFFFFB25E), alpha = 0.16f * glow)
    rotate(t * 70f, sun) {
        repeat(14) { i ->
            rotate(i * 360f / 14, sun) {
                val long = (90f + 26f * sin(t * 16f + i)) * density
                drawRoundRect(
                    Color(0xFFFFD27A), Offset(sun.x - 4f * density, sun.y - 74f * density - long), Size(8f * density, long),
                    androidx.compose.ui.geometry.CornerRadius(4f * density), alpha = 0.75f * glow,
                )
            }
        }
    }
    drawCircle(Color(0xFFFFE3A1), 78f * density, sun, alpha = 0.35f * glow)
    drawCircle(Color(0xFFFFD27A), 58f * density * pop(part(t, 0f, 0.5f)), sun, alpha = glow)
}

/** Confetti shot from both bottom corners, tumbling down. */
private fun DrawScope.party(t: Float, random: Random) {
    val s = t * 3.2f
    repeat(90) { i ->
        val left = i % 2 == 0
        val delay = random.nextFloat() * 0.5f
        val speed = 0.9f + random.nextFloat() * 0.75f
        val lean = 0.12f + random.nextFloat() * 0.62f
        val spin = 200f + random.nextFloat() * 500f
        val paper = if (Looks.now.id == 0) CONFETTI else Looks.now.sparks
        val color = paper[random.nextInt(paper.size)]
        val a = s - delay
        if (a <= 0f) return@repeat
        // Thrown up, slowed by the air, falling at a flutter.
        val slow = (1 - exp(-2.2f * a)) / 2.2f
        val x = (if (left) 0f else size.width) + (if (left) 1 else -1) * lean * speed * 2f * slow * size.width + sin(a * 5f + i) * 8f * density
        val y = size.height * (0.98f - speed * 1.75f * slow + 0.13f * a * a)
        if (y > size.height) return@repeat
        val at = Offset(x, y)
        rotate(a * spin, at) {
            val flat = abs(sin(a * 9f + i)).coerceAtLeast(0.15f)
            drawRect(color, Offset(x - 5f * density, y - 7.5f * density * flat), Size(10f * density, 15f * density * flat), alpha = 1f - part(t, 0.8f, 1f))
        }
    }
}
