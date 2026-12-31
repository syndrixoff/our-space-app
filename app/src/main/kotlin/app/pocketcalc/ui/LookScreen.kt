package app.pocketcalc.ui

import app.pocketcalc.ui.theme.fadingScroll
import app.pocketcalc.ui.theme.PageColumn
import android.graphics.Bitmap
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import app.pocketcalc.disguise.Disguise
import app.pocketcalc.ui.theme.MainColor
import app.pocketcalc.ui.theme.Mode
import app.pocketcalc.ui.theme.SecondaryButton
import app.pocketcalc.ui.theme.with
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketcalc.ui.theme.GlassCard
import app.pocketcalc.ui.theme.GlowBackground
import app.pocketcalc.ui.theme.HEART
import app.pocketcalc.ui.theme.Hand
import app.pocketcalc.ui.theme.InkCream
import app.pocketcalc.ui.theme.LocalCalm
import app.pocketcalc.ui.theme.Look
import app.pocketcalc.ui.theme.LookBook
import app.pocketcalc.ui.theme.Looks
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.Pen
import app.pocketcalc.ui.theme.ScreenTitle
import app.pocketcalc.ui.theme.Info
import app.pocketcalc.ui.theme.SectionLabel
import app.pocketcalc.ui.theme.Spot
import app.pocketcalc.ui.theme.Wobble
import app.pocketcalc.ui.theme.doodles
import app.pocketcalc.ui.theme.paper
import app.pocketcalc.ui.theme.penBubble
import app.pocketcalc.ui.theme.penned
import app.pocketcalc.ui.theme.press
import app.pocketcalc.ui.theme.spot
import app.pocketcalc.ui.theme.wobblyPath
import kotlin.math.hypot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Appearance: what the app pretends to be (its icon and name change with it), its main colour, every look as a small page
 * of itself, and the pens everything can be drawn with. A tap repaints the whole app from under the finger.
 */
@Composable
fun LookScreen(disguise: Disguise, onDisguiseChange: (Disguise) -> Unit, onSetUpSky: () -> Unit, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val view = LocalView.current
    val calm = LocalCalm.current
    val scope = rememberCoroutineScope()
    val spill = remember { Spill() }
    Box(Modifier.fillMaxSize()) {
        GlowBackground {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                ScreenTitle("Appearance", onBack)
                PageColumn(
                    gap = 16.dp,
                    modifier = Modifier.fillMaxSize().fadingScroll().padding(horizontal = 24.dp).padding(bottom = 32.dp),
                ) {
                    SectionLabel("Hide the app as")
                    GlassCard(Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("On your home screen this app is \"${stringResource(disguise.label)}\".", color = Palette.TextDim, fontSize = 14.sp, modifier = Modifier.weight(1f))
                            Info("Its icon, name, first screen and alerts all change together, once you leave the app.", "the disguise")
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            for (option in Disguise.entries) DisguiseTile(option, option == disguise, Modifier.weight(1f)) { if (option != disguise) onDisguiseChange(option) }
                        }
                        if (disguise == Disguise.SATELLA) SecondaryButton("Bunny's planet", Modifier.fillMaxWidth(), onClick = onSetUpSky)
                    }
                    SectionLabel("Main colour")
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp, vertical = 8.dp),
                    ) {
                        for (accent in listOf<MainColor?>(null) + MainColor.entries) {
                            AccentDot(accent, Looks.accent == accent) { at -> spill.over(view, at, scope, calm) { Looks.paint(context, accent) } }
                        }
                    }
                    SectionLabel("Light or dark")
                    GlassCard(Modifier.fillMaxWidth()) {
                        ModeChoice(Looks.mode, enabled = !Looks.dimsAfterDark) { mode, at -> spill.over(view, at, scope, calm) { Looks.turn(context, mode) } }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Dim by time of day", color = Palette.Text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                                Text(
                                    if (Looks.dimsAfterDark) "Light by day, dark from 7 pm to 6 am. Turn this off to choose above."
                                    else "Light by day, dark from 7 pm to 6 am, whatever the phone is set to.",
                                    color = Palette.TextDim, fontSize = 13.sp,
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Switch(
                                checked = Looks.dimsAfterDark,
                                onCheckedChange = { Looks.dimAfterDark(context, it) },
                                colors = SwitchDefaults.colors(checkedTrackColor = Palette.Rose, checkedThumbColor = Color.White),
                            )
                        }
                    }
                    SectionLabel("Light themes")
                    LookPages(LookBook.light) { look, at -> spill.over(view, at, scope, calm) { Looks.pick(context, look) } }
                    SectionLabel("Dark themes")
                    LookPages(LookBook.dark) { look, at -> spill.over(view, at, scope, calm) { Looks.pick(context, look) } }
                    SectionLabel("Drawn with")
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp, vertical = 8.dp),
                    ) {
                        PenTile(null, Looks.pen == null) { at -> spill.over(view, at, scope, calm) { Looks.use(context, null) } }
                        for (pen in Pen.entries) {
                            PenTile(pen, Looks.pen == pen) { at -> spill.over(view, at, scope, calm) { Looks.use(context, pen) } }
                        }
                    }
                }
            }
        }
        spill.Layer()
    }
}

/** System, Light or Dark: one pill in three. Greyed out while the clock decides. */
@Composable
private fun ModeChoice(chosen: Mode, enabled: Boolean, onPick: (Mode, Offset) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        for (mode in Mode.entries) {
            val spot = remember { Spot() }
            val on = mode == chosen
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .spot(spot)
                    .semantics {
                        role = Role.RadioButton
                        selected = on
                    }
                    .press(enabled = enabled) { if (!on) onPick(mode, spot.at) }
                    .clip(RoundedCornerShape(24.dp))
                    .background(if (on && enabled) Palette.Rose else Palette.PlumHigh)
                    .border(2.dp, if (on && !enabled) Palette.TextFaint else Color.Transparent, RoundedCornerShape(24.dp)),
            ) {
                Text(
                    mode.label, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                    color = if (!enabled) Palette.TextFaint else if (on) Palette.Ink else Palette.Text,
                )
            }
        }
    }
}

/** A main colour; null is the theme's own. */
@Composable
private fun AccentDot(accent: MainColor?, chosen: Boolean, onPick: (Offset) -> Unit) {
    val spot = remember { Spot() }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(64.dp)
            .spot(spot)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                selected = chosen
            }
            .press { onPick(spot.at) },
    ) {
        Box(
            Modifier.size(48.dp).border(3.dp, if (chosen) Palette.Text else Color.Transparent, CircleShape).padding(8.dp)
                .clip(CircleShape).background(accent?.fill ?: Looks.picked.rose),
        )
        Text(accent?.label ?: "Its own", color = if (chosen) Palette.Text else Palette.TextDim, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** Two pages to a row. */
@Composable
private fun LookPages(looks: List<Look>, onPick: (Look, Offset) -> Unit) {
    for (pair in looks.chunked(2)) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.fillMaxWidth()) {
            for (look in pair) LookPage(look.with(Looks.accent), look.id == (if (look.light) Looks.day else Looks.night).id, Modifier.weight(1f)) { onPick(look, it) }
            if (pair.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

/** One look as a small page: its paper, doodles and colours, a word from each of you, and its name in its own pen. */
@Composable
private fun LookPage(look: Look, chosen: Boolean, modifier: Modifier, onPick: (Offset) -> Unit) {
    val spot = remember { Spot() }
    val pen = Looks.pen ?: look.pen
    Box(
        modifier
            .height(168.dp)
            .spot(spot)
            .semantics {
                contentDescription = "${look.name}. ${look.tagline}" + if (chosen) ". In use" else ""
                role = Role.Button
            }
            .press { onPick(spot.at) },
    ) {
        Spacer(
            Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)).drawWithCache {
                val u = density * 0.74f
                val paper = paper(look, u)
                val doodles = doodles(look, look.doodle, 3 + look.id, u)
                val d = density
                val wide = size.width
                val theirs = penned(pen, wide * 0.50f, 27f * d, 12f * d, 5, look.high, look.line)
                val mine = penned(pen, wide * 0.42f, 27f * d, 12f * d, 8, look.rose, look.line)
                // The look's own first doodle, big: what it's about, at a glance.
                val sign = PathParser().parsePathString(look.doodles.first()).toPath()
                val signInk = Stroke(1.75f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                val words = Stroke(2.2f * d, cap = StrokeCap.Round)
                onDrawBehind {
                    drawRect(look.night)
                    paper()
                    doodles()
                    translate(12f * d, 13f * d) {
                        theirs(null)
                        scribble(wide * 0.50f, 27f * d, look.text, words)
                    }
                    translate(wide * 0.58f - 14f * d, 56f * d) {
                        mine(null)
                        scribble(wide * 0.42f, 27f * d, look.ink, words)
                    }
                    // The name's own strip of paper, so no doodle runs through the letters.
                    drawRect(look.night, Offset(0f, size.height - 62f * d), Size(wide, 62f * d), alpha = 0.86f)
                    translate(13f * d, 47f * d) {
                        scale(2.35f * d, 2.35f * d, Offset.Zero) { drawPath(sign, if (look.light) look.roseText else look.butter, style = signInk) }
                    }
                }
            },
        )
        Column(Modifier.align(Alignment.BottomStart).padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
            Text(look.name, color = look.text, fontSize = 23.sp, lineHeight = 24.sp, fontFamily = Hand, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(look.tagline, color = look.dim, fontSize = 11.5.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold, maxLines = 2)
        }
        // The page's edge, thicker round the one in use, with a heart pinned to its corner.
        Canvas(Modifier.fillMaxSize()) {
            val d = density
            val edge = wobblyPath(Wobble.closed(size.width, size.height, 16f * d, 14f * d, 0.8f * d, 40 + look.id))
            drawPath(edge, if (chosen) Palette.Rose else InkCream, alpha = if (chosen) 1f else 0.5f, style = Stroke((if (chosen) 3.4f else 1.6f) * d, join = StrokeJoin.Round))
        }
        if (chosen) {
            val heart = remember { PathParser().parsePathString(HEART).toPath() }
            Canvas(Modifier.align(Alignment.TopEnd).size(34.dp)) {
                val u = size.width / 24f
                scale(u, u, Offset.Zero) {
                    drawPath(heart, look.heart)
                    drawPath(heart, look.line, style = Stroke(1.8f, join = StrokeJoin.Round))
                }
            }
        }
    }
}

/** A line of made-up writing across the middle of a [w] × [h] bubble. */
private fun DrawScope.scribble(w: Float, h: Float, color: Color, stroke: Stroke) {
    drawLine(color, Offset(w * 0.15f, h * 0.51f), Offset(w * 0.50f, h * 0.49f), stroke.width, StrokeCap.Round, alpha = 0.85f)
    drawLine(color, Offset(w * 0.61f, h * 0.50f), Offset(w * 0.80f, h * 0.52f), stroke.width, StrokeCap.Round, alpha = 0.85f)
}

/** A pen, shown by drawing something with it; null is "whatever the theme uses". */
@Composable
private fun PenTile(pen: Pen?, chosen: Boolean, onPick: (Offset) -> Unit) {
    val spot = remember { Spot() }
    val shown = pen ?: Looks.now.pen
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(92.dp)
            .spot(spot)
            .semantics(mergeDescendants = true) { role = Role.Button }
            .press { onPick(spot.at) },
    ) {
        Spacer(
            Modifier.size(82.dp, 58.dp).drawWithCache {
                val draw = penned(shown, size.width, size.height, 15f * density, 19, if (chosen) Palette.Rose else Palette.PlumHigh, InkCream)
                val heart = PathParser().parsePathString(HEART).toPath()
                onDrawBehind {
                    draw(null)
                    val u = 1.25f * density
                    translate(size.width / 2f - 12f * u, size.height / 2f - 12.5f * u) {
                        scale(u, u, Offset.Zero) {
                            drawPath(heart, if (chosen) Palette.Ink else Palette.Text, style = Stroke(2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                        }
                    }
                }
            },
        )
        Text(pen?.label ?: "Its own", color = Palette.Text, fontSize = 21.sp, lineHeight = 23.sp, fontFamily = Hand, maxLines = 1, modifier = Modifier.padding(top = 8.dp))
        Text(
            pen?.about ?: "As the theme comes", color = Palette.TextDim, fontSize = 11.sp, lineHeight = 13.sp, fontWeight = FontWeight.Bold,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 2,
        )
    }
}

/**
 * The change itself: the new look spreads out from under the finger like spilt ink. A picture of the screen as it was
 * lies on top, with a growing hole in it; the real screen underneath has already changed.
 */
private class Spill {
    private class Old(val image: ImageBitmap, val at: Offset) {
        // Its own clock, already at the start: the first frame must show the old look whole.
        val grown = Animatable(0f)
    }

    private var old by mutableStateOf<Old?>(null)

    fun over(view: View, at: Offset, scope: CoroutineScope, calm: Boolean, change: () -> Unit) {
        // A second tap while it's still spreading: finish that one first.
        old = null
        val before = if (calm) null else picture(view)
        change()
        if (before == null) return
        val mine = Old(before, at)
        old = mine
        scope.launch {
            mine.grown.animateTo(1f, tween(SPILL_MS, easing = FastOutSlowInEasing))
            if (old === mine) old = null
        }
    }

    /** The screen as it is, or null if it can't be drawn into a picture: then the look simply changes. */
    private fun picture(view: View): ImageBitmap? = runCatching {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(android.graphics.Canvas(bitmap))
        bitmap.asImageBitmap()
    }.getOrNull()

    @Composable
    fun Layer() {
        val now = old ?: return
        val rim = Looks.now.rose
        val line = Looks.now.line
        Canvas(Modifier.fillMaxSize()) { spilt(now.image, now.at, now.grown.value, rim, line) }
    }
}

private const val SPILL_MS = 760

/** [image] with a blot of radius [p] (0 → the whole screen) missing round [at], its wet edge in [rim]. */
internal fun DrawScope.spilt(image: ImageBitmap, at: Offset, p: Float, rim: Color, line: Color) {
    val far = maxOf(
        hypot(at.x, at.y), hypot(size.width - at.x, at.y),
        hypot(at.x, size.height - at.y), hypot(size.width - at.x, size.height - at.y),
    )
    val r = far * 1.12f * p
    if (r < 1f) {
        drawImage(image)
        return
    }
    // The blot's edge is lumpier while it's small and smooths out as it runs.
    val points = Wobble.closed(r * 2f, r * 2f, r, (r * 0.42f).coerceIn(14f * density, 74f * density), r * (0.085f - 0.045f * p), 77)
    val blot: Path = wobblyPath(points, at.x - r, at.y - r)
    clipPath(blot, ClipOp.Difference) { drawImage(image) }
    drawPath(blot, rim, style = Stroke((15f - 7f * p) * density, join = StrokeJoin.Round))
    drawPath(blot, line, alpha = 0.9f, style = Stroke(2f * density, join = StrokeJoin.Round))
}
