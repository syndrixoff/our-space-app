package app.pocketcalc.pet

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform

enum class Eyes { OPEN, HAPPY, CLOSED, SAD, HEART, SURPRISED }

enum class Mouth { SMILE, CAT, OPEN, O, FLAT }

/**
 * One frame of the pet: everything the animation moves. Lengths are in pet units (the head is about 1 wide).
 * Mutable, so the screen can rewrite one instance every frame instead of allocating.
 */
data class Pose(
    var squashX: Float = 1f,
    var squashY: Float = 1f,
    var tilt: Float = 0f,
    var lift: Float = 0f,
    var lookX: Float = 0f,
    var lookY: Float = 0f,
    var blink: Float = 0f,
    var eyes: Eyes = Eyes.OPEN,
    var mouth: Mouth = Mouth.SMILE,
    var blush: Float = 0.45f,
    var arm: Float = 0f,
    var tail: Float = 0f,
    var earDroop: Float = 0f,
)

private class Look(
    val fur: Color,
    val patch: Color,
    val inner: Color,
    val feet: Color,
    val nose: Color,
)

private val Ink = Color(0xFF3B2F2F)
private val Shadow = Color(0x40000000)
private val Blush = Color(0xFFFF7F98)
private val Orange = Color(0xFFFFA53B)
private val Line = Stroke(width = 0.034f, cap = StrokeCap.Round, join = StrokeJoin.Round)
private val Thin = Stroke(width = 0.026f, cap = StrokeCap.Round, join = StrokeJoin.Round)

private fun look(species: Species) = when (species) {
    Species.CAT -> Look(Color(0xFFD9D2E6), Color(0xFFF6F2FA), Color(0xFFFFB6C4), Color(0xFFD9D2E6), Color(0xFFFF8FA3))
    Species.BUNNY -> Look(Color(0xFFFFFFFF), Color(0xFFFFEEF2), Color(0xFFFFB6C4), Color(0xFFFFFFFF), Color(0xFFFF8FA3))
    Species.BEAR -> Look(Color(0xFFC8976A), Color(0xFFEFD8BA), Color(0xFFEFD8BA), Color(0xFFB98559), Ink)
    Species.PENGUIN -> Look(Color(0xFF3F4A63), Color(0xFFFFFFFF), Color(0xFF3F4A63), Orange, Orange)
    Species.FOX -> Look(Color(0xFFF2884B), Color(0xFFFFFFFF), Color(0xFFFFE6D6), Color(0xFF3B2F2F), Ink)
    Species.DUCKLING -> Look(Color(0xFFFFD95A), Color(0xFFFFF1A8), Color(0xFFFFD95A), Orange, Orange)
}

/**
 * Draws the pet standing on the ground at [center] + 1 unit. [unit] is pixels per pet unit; the pet
 * is about 1.2 units wide and 1.8 tall (2 with bunny ears).
 */
fun DrawScope.drawPet(species: Species, pose: Pose, center: Offset, unit: Float) {
    val look = look(species)
    withTransform({
        translate(center.x, center.y)
        scale(unit, unit, pivot = Offset.Zero)
    }) {
        // The shadow stays on the ground and shrinks as the pet jumps.
        val shadow = (1f - pose.lift * 0.6f).coerceIn(0.5f, 1f)
        drawOval(Shadow, Offset(-0.44f * shadow, 0.94f), Size(0.88f * shadow, 0.12f))
        withTransform({
            translate(0f, -pose.lift)
            // Squash from the feet, so it looks grounded; tilt around the middle.
            scale(pose.squashX, pose.squashY, pivot = Offset(0f, 1f))
            rotate(pose.tilt, pivot = Offset(0f, 0.45f))
        }) {
            tail(species, look, pose)
            ears(species, look, pose)
            body(species, look, pose)
            head(species, look)
            face(species, look, pose)
        }
    }
}

private fun DrawScope.blob(c: Offset, rx: Float, ry: Float, fill: Color, outline: Boolean = true, rotation: Float = 0f) {
    rotate(rotation, pivot = c) {
        drawOval(fill, Offset(c.x - rx, c.y - ry), Size(rx * 2, ry * 2))
        if (outline) drawOval(Ink, Offset(c.x - rx, c.y - ry), Size(rx * 2, ry * 2), style = Line)
    }
}

/** A pointed ear with a softly rounded tip: outer base [a], tip [p], inner base [b]. */
private fun ear(a: Offset, p: Offset, b: Offset): Path = Path().apply {
    fun lerp(from: Offset, to: Offset, t: Float) = Offset(from.x + (to.x - from.x) * t, from.y + (to.y - from.y) * t)
    moveTo(a.x, a.y)
    val near = lerp(a, p, 0.82f)
    val far = lerp(b, p, 0.82f)
    lineTo(near.x, near.y)
    quadraticTo(p.x, p.y, far.x, far.y)
    lineTo(b.x, b.y)
    close()
}

private fun mirror(o: Offset) = Offset(-o.x, o.y)

private fun DrawScope.pointedEars(look: Look, pose: Pose, a: Offset, p: Offset, b: Offset, tip: Color?) {
    for (side in listOf(1f, -1f)) {
        val pa = if (side < 0) mirror(a) else a
        val pp = if (side < 0) mirror(p) else p
        val pb = if (side < 0) mirror(b) else b
        // Droopy ears fold outward around their base.
        rotate(-side * pose.earDroop * 28f, pivot = Offset((pa.x + pb.x) / 2, (pa.y + pb.y) / 2)) {
            val outer = ear(pa, pp, pb)
            drawPath(outer, look.fur)
            val inner = ear(
                Offset(pa.x + (pp.x - pa.x) * 0.18f + (pb.x - pa.x) * 0.22f, pa.y + (pp.y - pa.y) * 0.18f),
                Offset(pp.x + (pb.x - pp.x) * 0.15f, pp.y + 0.1f),
                Offset(pb.x + (pa.x - pb.x) * 0.2f, pb.y - 0.02f),
            )
            drawPath(inner, look.inner)
            if (tip != null) drawPath(ear(Offset(pp.x + (pa.x - pp.x) * 0.3f, pp.y + (pa.y - pp.y) * 0.3f), pp, Offset(pp.x + (pb.x - pp.x) * 0.3f, pp.y + (pb.y - pp.y) * 0.3f)), tip)
            drawPath(outer, Ink, style = Line)
        }
    }
}

private fun DrawScope.ears(species: Species, look: Look, pose: Pose) {
    when (species) {
        Species.CAT -> pointedEars(look, pose, Offset(-0.47f, -0.06f), Offset(-0.4f, -0.56f), Offset(-0.1f, -0.33f), null)
        Species.FOX -> pointedEars(look, pose, Offset(-0.48f, -0.04f), Offset(-0.44f, -0.66f), Offset(-0.08f, -0.33f), Ink)
        Species.BEAR -> for (x in listOf(-0.35f, 0.35f)) {
            blob(Offset(x, -0.28f), 0.15f, 0.15f, look.fur)
            blob(Offset(x, -0.27f), 0.075f, 0.075f, look.inner, outline = false)
        }
        Species.BUNNY -> for (side in listOf(-1f, 1f)) {
            val base = Offset(side * 0.17f, -0.3f)
            rotate(side * (10f + pose.earDroop * 55f), pivot = base) {
                blob(Offset(side * 0.17f, -0.62f), 0.105f, 0.32f, look.fur)
                blob(Offset(side * 0.17f, -0.6f), 0.05f, 0.22f, look.inner, outline = false)
            }
        }
        Species.PENGUIN, Species.DUCKLING -> Unit
    }
}

private fun DrawScope.tail(species: Species, look: Look, pose: Pose) {
    when (species) {
        Species.FOX -> rotate(pose.tail, pivot = Offset(0.26f, 0.82f)) {
            blob(Offset(0.48f, 0.56f), 0.16f, 0.33f, look.fur, rotation = 32f)
            // The white tip of the tail.
            rotate(32f, pivot = Offset(0.48f, 0.56f)) {
                drawOval(Color.White, Offset(0.48f - 0.1f, 0.56f - 0.33f + 0.01f), Size(0.2f, 0.17f))
            }
            blob(Offset(0.48f, 0.56f), 0.16f, 0.33f, Color.Transparent, rotation = 32f)
        }
        Species.CAT -> rotate(pose.tail, pivot = Offset(0.28f, 0.86f)) {
            val path = Path().apply {
                moveTo(0.26f, 0.86f)
                cubicTo(0.62f, 0.9f, 0.62f, 0.5f, 0.52f, 0.36f)
            }
            drawPath(path, Ink, style = Stroke(0.15f, cap = StrokeCap.Round))
            drawPath(path, look.fur, style = Stroke(0.09f, cap = StrokeCap.Round))
        }
        else -> Unit
    }
}

private fun DrawScope.body(species: Species, look: Look, pose: Pose) {
    // Feet, then body, then arms in front.
    for (x in listOf(-0.15f, 0.15f)) blob(Offset(x, 0.95f), 0.11f, 0.055f, look.feet)
    blob(Offset(0f, 0.68f), 0.34f, 0.29f, look.fur)
    blob(Offset(0f, 0.72f), if (species == Species.PENGUIN) 0.24f else 0.19f, if (species == Species.PENGUIN) 0.23f else 0.17f, look.patch, outline = false)
    // Left arm rests; the right one waves.
    blob(Offset(-0.33f, 0.64f), 0.075f, 0.12f, look.fur, rotation = 25f)
    rotate(-pose.arm, pivot = Offset(0.27f, 0.54f)) {
        blob(Offset(0.33f, 0.64f), 0.075f, 0.12f, look.fur, rotation = -25f)
    }
}

private fun DrawScope.head(species: Species, look: Look) {
    blob(Offset(0f, 0.06f), 0.5f, 0.43f, look.fur)
    when (species) {
        Species.PENGUIN -> for (x in listOf(-0.16f, 0.16f)) blob(Offset(x, 0.12f), 0.24f, 0.27f, look.patch, outline = false)
        Species.FOX -> for (x in listOf(-0.2f, 0.2f)) blob(Offset(x, 0.24f), 0.21f, 0.15f, look.patch, outline = false)
        Species.BEAR -> blob(Offset(0f, 0.24f), 0.17f, 0.12f, look.patch)
        Species.DUCKLING -> {
            // A little tuft on top.
            for (dx in listOf(-0.05f, 0f, 0.05f)) {
                drawArc(Ink, 180f, 120f, false, Offset(dx - 0.05f, -0.45f), Size(0.1f, 0.12f), style = Thin)
            }
        }
        else -> Unit
    }
}

private fun DrawScope.face(species: Species, look: Look, pose: Pose) {
    for (side in listOf(-1f, 1f)) eye(Offset(side * 0.19f, 0.1f), pose, side)
    for (side in listOf(-1f, 1f)) {
        drawOval(Blush.copy(alpha = 0.55f * pose.blush.coerceIn(0f, 1f)), Offset(side * 0.32f - 0.075f, 0.2f - 0.042f), Size(0.15f, 0.084f))
    }
    when (species) {
        Species.DUCKLING, Species.PENGUIN -> beak(species, pose)
        else -> {
            val noseY = if (species == Species.BEAR) 0.19f else 0.18f
            blob(Offset(0f, noseY), 0.04f, 0.028f, look.nose, outline = species != Species.BEAR && species != Species.FOX)
            mouth(Offset(0f, noseY + 0.07f), pose.mouth)
            if (species == Species.CAT) {
                for (side in listOf(-1f, 1f)) for (dy in listOf(-0.02f, 0.03f)) {
                    drawLine(Ink, Offset(side * 0.36f, 0.2f + dy), Offset(side * 0.5f, 0.18f + dy * 2), strokeWidth = 0.018f, cap = StrokeCap.Round)
                }
            }
        }
    }
}

private fun DrawScope.eye(c: Offset, pose: Pose, side: Float) {
    when (pose.eyes) {
        Eyes.HAPPY -> drawArc(Ink, 200f, 140f, false, Offset(c.x - 0.065f, c.y - 0.03f), Size(0.13f, 0.11f), style = Line)
        Eyes.CLOSED -> drawArc(Ink, 20f, 140f, false, Offset(c.x - 0.065f, c.y - 0.06f), Size(0.13f, 0.1f), style = Line)
        Eyes.HEART -> drawPath(heart(c, 0.07f), Color(0xFFFF4D6D))
        Eyes.OPEN, Eyes.SAD, Eyes.SURPRISED -> {
            val big = if (pose.eyes == Eyes.SURPRISED) 1.2f else 1f
            val open = (1f - pose.blink).coerceIn(0f, 1f)
            val rx = 0.066f * big
            val ry = 0.088f * big * open
            if (ry < 0.012f) {
                drawLine(Ink, Offset(c.x - rx, c.y), Offset(c.x + rx, c.y), strokeWidth = 0.03f, cap = StrokeCap.Round)
            } else {
                val e = Offset(c.x + pose.lookX * 0.03f, c.y + pose.lookY * 0.025f)
                drawOval(Ink, Offset(e.x - rx, e.y - ry), Size(rx * 2, ry * 2))
                drawCircle(Color.White, 0.027f * big, Offset(e.x - 0.022f, e.y - 0.035f * open))
                drawCircle(Color.White, 0.012f * big, Offset(e.x + 0.022f, e.y + 0.028f * open))
            }
            if (pose.eyes == Eyes.SAD) {
                // Brows tilted up in the middle.
                drawLine(Ink, Offset(c.x - side * 0.02f, c.y - 0.16f), Offset(c.x + side * 0.07f, c.y - 0.12f), strokeWidth = 0.026f, cap = StrokeCap.Round)
            }
        }
    }
}

private fun DrawScope.mouth(c: Offset, mouth: Mouth) {
    when (mouth) {
        Mouth.SMILE -> drawArc(Ink, 20f, 140f, false, Offset(c.x - 0.05f, c.y - 0.045f), Size(0.1f, 0.07f), style = Thin)
        Mouth.CAT -> for (side in listOf(-1f, 1f)) {
            drawArc(Ink, 0f, 180f, false, Offset(c.x + (if (side < 0) -0.07f else 0f), c.y - 0.03f), Size(0.07f, 0.05f), style = Thin)
        }
        Mouth.OPEN -> {
            drawOval(Color(0xFF5A2630), Offset(c.x - 0.055f, c.y - 0.035f), Size(0.11f, 0.09f))
            drawOval(Color(0xFFFF8FA3), Offset(c.x - 0.035f, c.y + 0.01f), Size(0.07f, 0.04f))
        }
        Mouth.O -> drawOval(Ink, Offset(c.x - 0.03f, c.y - 0.02f), Size(0.06f, 0.06f), style = Thin)
        Mouth.FLAT -> drawLine(Ink, Offset(c.x - 0.04f, c.y), Offset(c.x + 0.04f, c.y), strokeWidth = 0.026f, cap = StrokeCap.Round)
    }
}

private fun DrawScope.beak(species: Species, pose: Pose) {
    val open = pose.mouth == Mouth.OPEN || pose.mouth == Mouth.O
    if (species == Species.DUCKLING) {
        if (open) {
            blob(Offset(0f, 0.19f), 0.12f, 0.04f, Orange)
            blob(Offset(0f, 0.27f), 0.1f, 0.035f, Orange)
        } else {
            blob(Offset(0f, 0.21f), 0.13f, 0.055f, Orange)
            drawLine(Ink, Offset(-0.09f, 0.21f), Offset(0.09f, 0.21f), strokeWidth = 0.018f, cap = StrokeCap.Round)
        }
    } else {
        val beak = Path().apply {
            moveTo(-0.06f, 0.18f)
            lineTo(0.06f, 0.18f)
            lineTo(0f, if (open) 0.28f else 0.25f)
            close()
        }
        drawPath(beak, Orange)
        drawPath(beak, Ink, style = Thin)
    }
}

private fun heart(c: Offset, s: Float) = Path().apply {
    moveTo(c.x, c.y + s * 0.9f)
    cubicTo(c.x - s * 1.5f, c.y - s * 0.1f, c.x - s * 0.6f, c.y - s * 1.2f, c.x, c.y - s * 0.35f)
    cubicTo(c.x + s * 0.6f, c.y - s * 1.2f, c.x + s * 1.5f, c.y - s * 0.1f, c.x, c.y + s * 0.9f)
    close()
}
