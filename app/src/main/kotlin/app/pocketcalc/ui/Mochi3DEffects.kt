package app.pocketcalc.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import app.pocketcalc.pet.BunnyFace
import app.pocketcalc.pet.BunnyPose
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * What the 3D model doesn't have, drawn over her face where it is this frame: a deeper blush, hearts in her eyes,
 * tears, and stars round her head when she's dizzy. Fill the same area as the 3D view.
 */
@Composable
fun Mochi3DEffects(state: Mochi3DState, pose: BunnyPose, modifier: Modifier = Modifier) {
    val heart = remember { Path() }
    val star = remember { Path() }
    Canvas(modifier) {
        state.frame
        if (!state.ready) return@Canvas
        val a = state.anchors
        val unit = a[12]
        if (unit <= 0f) return@Canvas
        val t = pose.timeMs / 1000f
        val face = pose.face

        // Blush: deeper when she's shy, loved or held a long time.
        val blush = ((pose.blush - 1f) * 0.45f + if (face == BunnyFace.SHY || face == BunnyFace.LOVING) 0.35f else 0f).coerceIn(0f, 0.75f)
        if (blush > 0.02f) {
            for (side in 0..1) {
                val c = Offset(a[4 + side * 2], a[5 + side * 2])
                val r = unit * 0.1f
                drawOval(Blush.copy(alpha = blush), topLeft = c - Offset(r * 1.3f, r * 0.75f), size = Size(r * 2.6f, r * 1.5f))
            }
        }
        // Heart eyes: a beating heart over each eye.
        if (face == BunnyFace.LOVING) {
            val beat = 1f + 0.12f * sin(t * 9f).coerceAtLeast(0f)
            for (side in 0..1) drawHeart(heart, Offset(a[side * 2], a[side * 2 + 1]), unit * 0.15f * beat, Heart)
        }
        // Tears: drops that well up under each eye and fall.
        if (face == BunnyFace.SAD) {
            for (side in 0..1) {
                for (k in 0..1) {
                    val s = ((t * 0.8f + k * 0.5f + side * 0.27f) % 1f)
                    val x = a[side * 2] + (if (side == 0) 1f else -1f) * unit * 0.06f
                    val y = a[side * 2 + 1] + unit * (0.1f + s * 0.45f)
                    val r = unit * 0.035f * (1f - s * 0.4f)
                    drawCircle(Tear.copy(alpha = 0.9f * (1f - s)), r, Offset(x, y))
                    drawCircle(Tear.copy(alpha = 0.9f * (1f - s)), r * 0.6f, Offset(x, y - r * 1.1f))
                }
            }
        }
        // Dizzy: three stars circling over her head.
        val dizzy = state.actor.physics.dizzy
        if (dizzy > 0f) {
            val fade = (dizzy / 0.5f).coerceAtMost(1f)
            for (k in 0..2) {
                val angle = t * 4f + k * 2f * PI.toFloat() / 3f
                val c = Offset(a[8] + cos(angle) * unit * 0.45f, a[9] + sin(angle) * unit * 0.12f)
                drawStar(star, c, unit * 0.09f, Star.copy(alpha = fade))
            }
        }
    }
}

private fun DrawScope.drawHeart(path: Path, center: Offset, size: Float, color: Color) {
    path.reset()
    path.moveTo(0f, size * 0.35f)
    path.cubicTo(-size * 1.1f, -size * 0.35f, -size * 0.45f, -size * 1.05f, 0f, -size * 0.45f)
    path.cubicTo(size * 0.45f, -size * 1.05f, size * 1.1f, -size * 0.35f, 0f, size * 0.35f)
    path.close()
    translate(center.x, center.y) { drawPath(path, color) }
}

private fun DrawScope.drawStar(path: Path, center: Offset, size: Float, color: Color) {
    path.reset()
    for (i in 0 until 10) {
        val r = if (i % 2 == 0) size else size * 0.45f
        val angle = -PI.toFloat() / 2f + i * PI.toFloat() / 5f
        if (i == 0) path.moveTo(cos(angle) * r, sin(angle) * r) else path.lineTo(cos(angle) * r, sin(angle) * r)
    }
    path.close()
    translate(center.x, center.y) { drawPath(path, color) }
}

private val Blush = Color(0xFFFF7FA0)
private val Heart = Color(0xFFFF4F7B)
private val Tear = Color(0xFF8FD3FF)
private val Star = Color(0xFFFFD54F)
