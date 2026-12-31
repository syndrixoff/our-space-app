package app.pocketcalc.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.dp
import app.pocketcalc.ui.theme.Look
import app.pocketcalc.ui.theme.LookBook
import app.pocketcalc.ui.theme.Looks
import app.pocketcalc.ui.theme.mix

/** Mochi's room and the panel under it, by day (6:00 to 18:59) and by night, with the design's colours. */
internal class RoomColors(
    val wall: Color,
    val title: Color,
    val subtitle: Color,
    /** Window frame, sill, picture rail, skirting and shelf. */
    val wood: Color,
    val wainscot: Color,
    val floor: Color,
    val joint: Color,
    val sky: Color,
    val rug: Color,
    val rugDots: Color,
    val jarGlass: Color,
    val panel: Color,
    val panelText: Color,
    val track: Color,
    val full: Color,
    val meter: Color,
    /** Play and Hug, and the menu button. */
    val button: Color,
    val buttonText: Color,
    val menu: Color,
    val link: Color,
    val ink: Color,
    val day: Boolean,
)

internal val DayRoom = RoomColors(
    wall = Color(0xFFFBDCD2), title = Color(0xFF3A1F38), subtitle = Color(0xFF7D5A6B), wood = Color(0xFFFFF4EA),
    wainscot = Color(0xFFF4C8BC), floor = Color(0xFFD9A583), joint = Color(0xFFC99170), sky = Color(0xFFA9E0EC),
    rug = Color(0xFF4FA9AE), rugDots = Color(0xFFC5ECE8), jarGlass = Color(0x66FFFFFF), panel = Color(0xFFFFF8F1),
    panelText = Color(0xFF3A1F38), track = Color(0xFFEFD5CA), full = Color(0xFFE0567A), meter = Color(0xFF2F8790),
    button = Color(0xFFF8E1D8), buttonText = Color(0xFF3A1428), menu = Color(0xFFFFF8F1), link = Color(0xFF1F6F76),
    ink = Color(0xFF7A5468), day = true,
)

internal val NightRoom = RoomColors(
    wall = Color(0xFF4A3450), title = Color(0xFFFFF3EA), subtitle = Color(0xFFD7C1D1), wood = Color(0xFF8A6470),
    wainscot = Color(0xFF3D2A44), floor = Color(0xFF6A4644), joint = Color(0xFF573837), sky = Color(0xFF1F2A52),
    rug = Color(0xFF2F7F86), rugDots = Color(0xFF8FD3CF), jarGlass = Color(0x2EFFFFFF), panel = Color(0xFF2A1B30),
    panelText = Color(0xFFFFF3EA), track = Color(0xFF4C3754), full = Color(0xFFFF9DB0), meter = Color(0xFF7FD6CE),
    button = Color(0xFF46314D), buttonText = Color(0xFFFFF3EA), menu = Color(0xFF2A1B30), link = Color(0xFF8FE0D8),
    ink = Color(0xFFFFF3EA), day = false,
)

/**
 * Her room in the look in use, main colour included, like every other page: a light look has a bright room, a dark one a dark
 * room, both a little lighter by day.
 */
internal fun roomFor(day: Boolean): RoomColors {
    val look = Looks.now
    return painted.getOrPut(look to day) { roomIn(look, day) }
}

private val painted = HashMap<Pair<Look, Boolean>, RoomColors>()

internal fun roomIn(look: Look, day: Boolean): RoomColors = when {
    look.light -> brightRoom(look, day)
    // As designed, by night.
    look == LookBook.Plum && !day -> NightRoom
    else -> darkRoom(look, day)
}

private fun brightRoom(look: Look, day: Boolean): RoomColors {
    val ink = look.text
    // By lamplight the same paint looks a shade deeper, not greyer.
    val wall = if (day) look.wall else mix(look.wall, look.hero, 0.45f)
    val panel = if (day) look.cream else look.night
    return RoomColors(
        wall = wall, title = ink, subtitle = mix(ink, wall, 0.28f), wood = mix(Color(0xFFFFF7EC), wall, 0.18f),
        wainscot = mix(look.hero, look.line, 0.09f), floor = mix(DayRoom.floor, wall, 0.12f), joint = mix(DayRoom.joint, wall, 0.08f),
        sky = if (day) DayRoom.sky else NightRoom.sky,
        rug = look.rug, rugDots = mix(look.rug, Color.White, 0.62f), jarGlass = DayRoom.jarGlass, panel = panel,
        panelText = ink, track = mix(panel, ink, 0.14f),
        full = look.rose,
        meter = look.mint,
        button = mix(panel, look.rose, 0.22f), buttonText = ink, menu = panel,
        link = look.mintText,
        ink = look.line, day = day,
    )
}

private fun darkRoom(look: Look, day: Boolean) = RoomColors(
    // Daylight through the window: the same paint, lit.
    wall = if (day) mix(look.hero, look.high, 0.6f) else look.hero, title = look.text, subtitle = look.dim, wood = mix(look.high, Color(0xFFC08A6A), if (day) 0.6f else 0.45f),
    wainscot = mix(look.hero, look.night, 0.55f), floor = mix(look.night, Color(0xFF9A6A50), 0.42f), joint = mix(look.night, Color(0xFF9A6A50), 0.26f),
    sky = if (day) mix(DayRoom.sky, look.night, 0.15f) else mix(NightRoom.sky, look.night, 0.35f), rug = mix(look.rug, look.night, 0.35f), rugDots = mix(look.rug, look.text, 0.6f),
    jarGlass = NightRoom.jarGlass, panel = look.night, panelText = look.text, track = look.divider, full = look.rose, meter = look.mint,
    button = look.high, buttonText = look.text, menu = look.night, link = look.mintText, ink = look.line, day = day,
)

/** How far above the panel her feet stand, and how big she's drawn (ears to feet is about 87% of it). */
internal val GroundAbovePanel = 72.dp
internal val PetHeight = 286.dp

private val Sun = Color(0xFFFFD27A)
private val Moon = Color(0xFFFFE9A8)
private val Star = Color(0xFFFFF3EA)
private val Leaf = Color(0xFF5FAE8E)
private val Pot = Color(0xFFE98A6D)
private val PotRim = Color(0xFFD9775C)
private val Lid = Color(0xFFC98F62)
private val JarRim = Color(0xFFCFF1EE)
private val Paper = Color(0xFFFFD7DE)
private val Heart = Color(0xFFFF7F98)
private val Bowl = Color(0xFF7FD6CE)
private val BowlRim = Color(0xFF4C9FA3)
private val Carrot = Color(0xFFF29457)
private val Ball = Color(0xFFFF9DB0)
private val Stripe = Color(0xFFFFF3EA)
private val EnvelopeBody = Color(0xFFFFF3EA)
private val EnvelopeLine = Color(0xFFE8B9AC)
private val EnvelopeHeart = Color(0xFFF0607F)

/** A heart 24 units across, for the jar and the envelope. */
internal fun heartPath() = Path().apply {
    moveTo(12f, 21f)
    cubicTo(5f, 16f, 2f, 12f, 2f, 8.5f)
    cubicTo(2f, 5.4f, 4.4f, 3f, 7.4f, 3f)
    cubicTo(9.3f, 3f, 11f, 4f, 12f, 5.6f)
    cubicTo(13f, 4f, 14.7f, 3f, 16.6f, 3f)
    cubicTo(19.6f, 3f, 22f, 5.4f, 22f, 8.5f)
    cubicTo(22f, 12f, 19f, 16f, 12f, 21f)
    close()
}

/**
 * The room behind her, drawn once per size and time of day: wall, picture rail, wainscot and wooden floor, the arched
 * window (sun and a cloud, or the moon and stars), the shelf with a plant and the jar of notes, the rug, her bowl and
 * her ball. [panelTop] is where the panel starts (the floor runs on under it); the furniture rises in by [risen].
 * While [toys] has the ball or a carrot in the air, the room leaves it out (the pet's canvas draws it flying).
 */
internal fun Modifier.room(colors: RoomColors, panelTop: () -> Float, risen: () -> Float, toys: Toys? = null): Modifier = drawWithCache {
    fun d(v: Float) = v.dp.toPx()
    val w = size.width
    val top = panelTop()
    val trim = top - d(153f)
    val rail = trim - d(80f)
    val rise = d(34f)

    // The window: an arch on a rectangle, in its frame.
    val win = Rect(d(16f), rail - d(144f), d(111f), rail - d(24f))
    fun arch(r: Rect) = Path().apply {
        val radius = r.width / 2f
        moveTo(r.left, r.bottom)
        lineTo(r.left, r.top + radius)
        arcTo(Rect(r.left, r.top, r.right, r.top + r.width), 180f, 180f, false)
        lineTo(r.right, r.bottom)
        close()
    }
    val frame = arch(win)
    val pane = Rect(win.left + d(8f), win.top + d(8f), win.right - d(8f), win.bottom - d(5f))
    val sky = arch(pane)
    val heart = heartPath()
    val dots = Stroke(width = d(2.5f), cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(d(4f), d(6.5f))))
    val leafStroke = Stroke(width = d(2.5f), cap = StrokeCap.Round)
    val stripe = Stroke(width = d(2.5f))
    val rim = Stroke(width = d(2f))
    val leftLeaf = Path().apply {
        moveTo(w - d(87f), rail - d(85f))
        quadraticBezierTo(w - d(104f), rail - d(96f), w - d(99f), rail - d(113f))
        quadraticBezierTo(w - d(86f), rail - d(100f), w - d(87f), rail - d(85f))
    }
    val rightLeaf = Path().apply {
        moveTo(w - d(86f), rail - d(85f))
        quadraticBezierTo(w - d(88f), rail - d(108f), w - d(74f), rail - d(119f))
        quadraticBezierTo(w - d(72f), rail - d(96f), w - d(86f), rail - d(85f))
    }
    val pot = Path().apply {
        moveTo(w - d(98f), rail - d(84f))
        lineTo(w - d(75f), rail - d(84f))
        lineTo(w - d(78f), rail - d(59f))
        lineTo(w - d(95f), rail - d(59f))
        close()
    }
    val bowlX = w * 0.123f
    val bowl = Path().apply {
        moveTo(bowlX - d(26f), trim + d(33f))
        lineTo(bowlX + d(26f), trim + d(33f))
        lineTo(bowlX + d(20f), trim + d(63f))
        lineTo(bowlX - d(20f), trim + d(63f))
        close()
    }
    val carrot = Path().apply {
        moveTo(bowlX - d(16f), trim + d(33f))
        lineTo(bowlX - d(6f), trim + d(15f))
        lineTo(bowlX + d(4f), trim + d(33f))
        close()
        moveTo(bowlX - d(4f), trim + d(33f))
        lineTo(bowlX + d(5f), trim + d(19f))
        lineTo(bowlX + d(13f), trim + d(33f))
        close()
    }
    val rugRx = minOf(d(172f), w * 0.44f)
    val rug = Rect(w / 2f - rugRx, trim + d(39f), w / 2f + rugRx, trim + d(113f))
    val rugDots = Rect(rug.left + d(24f), rug.top + d(10f), rug.right - d(24f), rug.bottom - d(10f))
    val ball = Offset(w * 0.892f, trim + d(51.5f))
    val ballR = d(16.5f)
    val ballClip = Path().apply { addOval(Rect(ball, ballR)) }
    // Where the floorboards' ends meet, row by row.
    val joints = floatArrayOf(0.18f, 0.66f, 0.4f, 0.9f, 0.12f, 0.58f)

    onDrawBehind {
        // The walls and floor stay put.
        drawRect(colors.wall)
        drawRect(colors.wood, Offset(0f, rail), Size(w, d(7f)))
        drawRect(colors.wainscot, Offset(0f, rail + d(7f)), Size(w, trim - rail - d(7f)))
        drawRect(colors.wood, Offset(0f, trim), Size(w, d(9f)))
        drawRect(colors.floor, Offset(0f, trim + d(9f)), Size(w, size.height - trim))
        drawRect(colors.joint, Offset(0f, trim + d(51f)), Size(w, d(2f)))
        drawRect(colors.joint, Offset(0f, trim + d(109f)), Size(w, d(2f)))
        val rows = floatArrayOf(trim + d(9f), trim + d(53f), trim + d(111f), top + d(40f))
        for (i in joints.indices) {
            val row = i / 2
            drawRect(colors.joint, Offset(w * joints[i], rows[row]), Size(d(2f), rows[row + 1] - rows[row] - if (row < 2) d(2f) else 0f))
        }

        // The furniture rises into place.
        val p = risen()
        val a = p.coerceIn(0f, 1f)
        translate(0f, (1f - p) * rise) {
            drawPath(frame, colors.wood, alpha = a)
            drawPath(sky, colors.sky, alpha = a)
            clipPath(sky) {
                if (colors.day) {
                    drawCircle(Sun, d(13f), Offset(win.left + d(62f), win.top + d(39f)), alpha = a)
                    val cloud = Offset(win.left + d(39f), win.top + d(77f))
                    drawCircle(Color.White, d(8f), cloud + Offset(-d(8f), d(1f)), alpha = a)
                    drawCircle(Color.White, d(10f), cloud + Offset(d(4f), -d(4f)), alpha = a)
                    drawCircle(Color.White, d(7f), cloud + Offset(d(14f), d(2f)), alpha = a)
                    drawRoundRect(Color.White, cloud + Offset(-d(16f), d(1f)), Size(d(37f), d(8f)), CornerRadius(d(4f)), alpha = a)
                } else {
                    val moon = Offset(win.left + d(61f), win.top + d(38f))
                    drawCircle(Moon, d(13f), moon, alpha = a)
                    drawCircle(colors.sky, d(11f), moon + Offset(d(7f), -d(5f)), alpha = a)
                    for (star in arrayOf(Offset(d(28f), d(36f)), Offset(d(22f), d(56f)), Offset(d(36f), d(72f)), Offset(d(69f), d(75f)))) {
                        drawCircle(Star, d(1.7f), Offset(win.left, win.top) + star, alpha = a)
                    }
                }
            }
            // The window's cross bars and sill.
            drawRect(colors.wood, Offset(win.center.x - d(2f), pane.top), Size(d(4f), pane.height), alpha = a)
            drawRect(colors.wood, Offset(pane.left, win.top + d(57f)), Size(pane.width, d(4f)), alpha = a)
            drawRoundRect(colors.wood, Offset(d(8f), win.bottom), Size(d(112f), d(9f)), CornerRadius(d(4.5f)), alpha = a)

            // The shelf, the plant and the jar of notes.
            drawRoundRect(colors.wood, Offset(w - d(108f), rail - d(58f)), Size(d(98f), d(8.5f)), CornerRadius(d(3f)), alpha = a)
            drawRect(colors.wood, Offset(w - d(95f), rail - d(50f)), Size(d(4f), d(14f)), alpha = a)
            drawRect(colors.wood, Offset(w - d(24f), rail - d(50f)), Size(d(4f), d(14f)), alpha = a)
            drawPath(leftLeaf, Leaf, alpha = a)
            drawPath(rightLeaf, Leaf, alpha = a)
            drawLine(Leaf, Offset(w - d(87f), rail - d(84f)), Offset(w - d(86f), rail - d(96f)), leafStroke.width, StrokeCap.Round, alpha = a)
            drawPath(pot, Pot, alpha = a)
            drawRect(PotRim, Offset(w - d(99f), rail - d(87f)), Size(d(25f), d(4f)), alpha = a)
            drawRoundRect(colors.jarGlass, Offset(w - d(59f), rail - d(97f)), Size(d(39f), d(39f)), CornerRadius(d(8f)), alpha = a)
            rotate(-14f, Offset(w - d(46f), rail - d(82f))) {
                drawRect(Paper, Offset(w - d(52f), rail - d(87f)), Size(d(13f), d(9f)), alpha = a)
            }
            rotate(9f, Offset(w - d(47f), rail - d(69f))) {
                drawRect(Color.White, Offset(w - d(54f), rail - d(74f)), Size(d(14f), d(10f)), alpha = a)
            }
            translate(w - d(39f), rail - d(78f)) { scale(d(11f) / 24f, pivot = Offset.Zero) { drawPath(heart, Heart, alpha = a) } }
            drawRoundRect(JarRim, Offset(w - d(59f), rail - d(97f)), Size(d(39f), d(39f)), CornerRadius(d(8f)), style = rim, alpha = a)
            drawRoundRect(Lid, Offset(w - d(61f), rail - d(106f)), Size(d(43f), d(9f)), CornerRadius(d(3f)), alpha = a)

            // The rug, her bowl with a carrot, her ball.
            drawOval(colors.rug, rug.topLeft, rug.size, alpha = a)
            drawOval(colors.rugDots, rugDots.topLeft, rugDots.size, style = dots, alpha = a)
            drawLine(Leaf, Offset(bowlX - d(8f), trim + d(19f)), Offset(bowlX - d(12f), trim + d(8f)), leafStroke.width, StrokeCap.Round, alpha = a)
            drawLine(Leaf, Offset(bowlX + d(2f), trim + d(22f)), Offset(bowlX + d(6f), trim + d(11f)), leafStroke.width, StrokeCap.Round, alpha = a)
            toys?.frame
            if (toys?.carrotFlying != true) drawPath(carrot, Carrot, alpha = a)
            drawPath(bowl, Bowl, alpha = a)
            drawOval(BowlRim, Offset(bowlX - d(26f), trim + d(30f)), Size(d(52f), d(7f)), alpha = a)
            if (toys?.ballOut != true) drawBall(ball, ballR, 0f, ballClip, stripe, a)
        }
    }
}

/** Where her bowl's carrot and her ball rest in the room drawn by [room], on a screen [width] wide. */
internal fun bowlSpot(width: Float, panelTop: Float, density: Float) = Offset(width * 0.123f, panelTop - 153f * density + 27f * density)
internal fun ballSpot(width: Float, panelTop: Float, density: Float) = Offset(width * 0.892f, panelTop - 153f * density + 51.5f * density)
internal const val BALL_RADIUS_DP = 16.5f

/** Her ball: pink with two cream stripes, turned [turn] degrees as it rolls. [clip] is a scratch path. */
internal fun DrawScope.drawBall(center: Offset, r: Float, turn: Float, clip: Path, stripe: Stroke, alpha: Float = 1f) {
    drawCircle(Ball, r, center, alpha = alpha)
    clip.rewind()
    clip.addOval(Rect(center, r))
    clipPath(clip) {
        rotate(turn, center) {
            drawArc(Stripe, 0f, 90f, false, center + Offset(-r * 2.1f, -r * 2.1f), Size(r * 2.2f, r * 2.2f), style = stripe, alpha = alpha)
            drawArc(Stripe, 180f, 90f, false, center + Offset(-r * 0.1f, -r * 0.1f), Size(r * 2.2f, r * 2.2f), style = stripe, alpha = alpha)
        }
    }
}

/** A carrot from her bowl, [length] long, pointing [turn] degrees from straight up. */
internal fun DrawScope.drawCarrot(center: Offset, length: Float, turn: Float) {
    rotate(turn, center) {
        val half = length / 2f
        val body = Path().apply {
            moveTo(center.x - length * 0.2f, center.y - half * 0.55f)
            lineTo(center.x + length * 0.2f, center.y - half * 0.55f)
            lineTo(center.x, center.y + half)
            close()
        }
        drawPath(body, Carrot)
        drawLine(Leaf, Offset(center.x, center.y - half * 0.55f), Offset(center.x - length * 0.12f, center.y - half), length * 0.09f, StrokeCap.Round)
        drawLine(Leaf, Offset(center.x, center.y - half * 0.55f), Offset(center.x + length * 0.12f, center.y - half * 0.95f), length * 0.09f, StrokeCap.Round)
    }
}

/**
 * The envelope she's hiding something in, [width] across, leaning against her at [center]. Strokes come in, so a
 * frame draws it without allocating.
 */
internal fun DrawScope.envelope(center: Offset, width: Float, heart: Path, edge: Stroke) {
    val height = width * 0.68f
    val corner = Offset(center.x - width / 2f, center.y - height / 2f)
    rotate(17f, center) {
        drawRoundRect(EnvelopeBody, corner, Size(width, height), CornerRadius(width * 0.06f))
        drawRoundRect(EnvelopeLine, corner, Size(width, height), CornerRadius(width * 0.06f), style = edge)
        val fold = Offset(center.x, center.y + height * 0.06f)
        drawLine(EnvelopeLine, corner + Offset(width * 0.04f, height * 0.06f), fold, edge.width, StrokeCap.Round)
        drawLine(EnvelopeLine, corner + Offset(width * 0.96f, height * 0.06f), fold, edge.width, StrokeCap.Round)
        val size = width * 0.3f
        translate(center.x - size / 2f, center.y + height * 0.02f) { scale(size / 24f, pivot = Offset.Zero) { drawPath(heart, EnvelopeHeart) } }
    }
}
