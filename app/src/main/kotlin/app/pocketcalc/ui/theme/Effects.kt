package app.pocketcalc.ui.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.dp
import kotlin.math.sin
import kotlin.random.Random

/**
 * A burst of hearts floating up from [origin] (fractions of the area: 0.5, 0.85 is low and
 * centred), each drifting and spinning a little, fading out. Plays each time [trigger] changes to a
 * value above 0. Draws nothing in between, so it costs nothing when idle.
 */
@Composable
fun HeartBurst(trigger: Long, modifier: Modifier = Modifier, origin: Offset = Offset(0.5f, 0.85f), count: Int = 16) {
    val progress = remember { Animatable(1f) }
    val seeds = remember(trigger) {
        val random = Random(trigger)
        List(count) {
            Heart(
                dx = random.nextFloat() * 2 - 1,
                rise = 0.35f + random.nextFloat() * 0.45f,
                size = 14f + random.nextFloat() * 18f,
                delay = random.nextFloat() * 0.35f,
                spin = random.nextFloat() * 50 - 25,
                wobble = random.nextFloat() * 6.28f,
                color = listOf(Palette.Rose, Palette.Violet, Palette.Peach, Color(0xFFFF8FB1))[random.nextInt(4)],
            )
        }
    }
    LaunchedEffect(trigger) {
        if (trigger <= 0) return@LaunchedEffect
        progress.snapTo(0f)
        progress.animateTo(1f, tween(2_000, easing = LinearEasing))
    }
    Canvas(modifier) {
        val t = progress.value
        if (t >= 1f) return@Canvas
        for (heart in seeds) {
            val local = ((t - heart.delay) / (1 - heart.delay)).coerceIn(0f, 1f)
            if (local <= 0f) continue
            val eased = 1 - (1 - local) * (1 - local)
            val x = size.width * origin.x + heart.dx * size.width * 0.28f * eased + sin(heart.wobble + local * 9) * 10.dp.toPx() * local
            val y = size.height * origin.y - eased * size.height * heart.rise
            val alpha = if (local < 0.15f) local / 0.15f else (1 - local).coerceIn(0f, 1f) / 0.85f
            val s = heart.size.dp.toPx() * (0.6f + 0.4f * minOf(1f, local * 4))
            heartAt(Offset(x, y), s, heart.color.copy(alpha = alpha.coerceIn(0f, 1f)), heart.spin * local)
        }
    }
}

/**
 * A heartbeat for icons: lub-dub, then a rest. Unlike an endless animation it asks for no frames
 * while resting, so a beating heart on screen costs almost nothing.
 */
@Composable
fun rememberHeartbeat(restMs: Long = 1_600): androidx.compose.runtime.State<Float> {
    val beat = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        while (true) {
            beat.animateTo(1.14f, tween(130))
            beat.animateTo(1f, tween(150))
            beat.animateTo(1.08f, tween(110))
            beat.animateTo(1f, tween(220))
            kotlinx.coroutines.delay(restMs)
        }
    }
    return beat.asState()
}

private class Heart(val dx: Float, val rise: Float, val size: Float, val delay: Float, val spin: Float, val wobble: Float, val color: Color)

private fun DrawScope.heartAt(center: Offset, size: Float, color: Color, degrees: Float) {
    val path = Path().apply {
        // A heart in a unit box, scaled to size.
        moveTo(0.5f, 0.9f)
        cubicTo(0.1f, 0.62f, -0.05f, 0.35f, 0.2f, 0.15f)
        cubicTo(0.35f, 0.03f, 0.5f, 0.12f, 0.5f, 0.28f)
        cubicTo(0.5f, 0.12f, 0.65f, 0.03f, 0.8f, 0.15f)
        cubicTo(1.05f, 0.35f, 0.9f, 0.62f, 0.5f, 0.9f)
        close()
    }
    translate(center.x - size / 2, center.y - size / 2) {
        rotate(degrees, Offset(size / 2, size / 2)) {
            scale(size, pivot = Offset.Zero) { drawPath(path, color) }
        }
    }
}
