package app.pocketcalc.ui.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measured
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// How a page comes in: its parts one after another once the change of page is done, and where something still has to
// load, soft shapes in its place.

/** A page's parts start to come in this long after the page, while it is still fading in: waiting for it feels slow. */
internal const val PAGE_WAIT_MS = 30
/** From one part to the next. A page's later parts (below the fold) come in together. */
internal const val PART_EVERY_MS = 35
internal const val PART_MS = 200
private const val PARTS = 7
private const val PAGE_MS = PAGE_WAIT_MS + PART_EVERY_MS * PARTS + PART_MS

/**
 * Scrolls a page, and lets what goes off the top fade out instead of being cut. With [clock], the page reaches up behind
 * the phone's status bar, and nothing that scrolls stays visible there.
 */
@Composable
fun Modifier.fadingScroll(state: ScrollState = rememberScrollState(), enabled: Boolean = true, clock: Boolean = false): Modifier {
    val bar = if (clock) WindowInsets.statusBars.getTop(LocalDensity.current).toFloat() else 0f
    return graphicsLayer { compositingStrategy = if (state.value > 0) CompositingStrategy.Offscreen else CompositingStrategy.Auto }
        .drawWithContent {
            drawContent()
            if (state.value > 0) {
                val fade = 24.dp.toPx()
                // Little by little over the first bit of scrolling, so the top of a page never blinks away.
                val left = Color.Black.copy(alpha = 1f - (state.value / (fade * 2)).coerceAtMost(1f))
                val high = bar + fade
                drawRect(
                    Brush.verticalGradient(0f to left, bar / high to left, 1f to Color.Black, startY = 0f, endY = high),
                    size = Size(size.width, high),
                    blendMode = BlendMode.DstIn,
                )
            }
        }
        .verticalScroll(state, enabled)
}

/** How far part [index] of a page is in, [ms] after the page came: 0 to 1, slowing down as it arrives. */
internal fun partShown(index: Int, ms: Float): Float =
    EaseOut.transform(((ms - PAGE_WAIT_MS - minOf(index, PARTS) * PART_EVERY_MS) / PART_MS).coerceIn(0f, 1f))

/**
 * A page's main column. Its children, whatever they are, come in one after another from the top, each rising a little
 * as it fades in. What is added later just appears. Meant for a scrolling page: weights have no meaning here.
 */
@Composable
fun PageColumn(modifier: Modifier = Modifier, gap: Dp = 0.dp, center: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val calm = LocalCalm.current
    // Steady, as clocks are; each part eases by it.
    val clock = remember { Animatable(if (calm) PAGE_MS.toFloat() else 0f) }
    LaunchedEffect(Unit) { clock.animateTo(PAGE_MS.toFloat(), tween(PAGE_MS, easing = LinearEasing)) }
    Layout(content = { PageScope.content() }, modifier = modifier) { parts, limits ->
        val space = gap.roundToPx()
        val placed = parts.map { it.measure(limits.copy(minWidth = 0, minHeight = 0)) }
        val wide = (placed.maxOfOrNull { it.width } ?: 0).coerceIn(limits.minWidth, limits.maxWidth)
        val high = placed.sumOf { it.height } + space * (placed.size - 1).coerceAtLeast(0)
        layout(wide, high.coerceIn(limits.minHeight, limits.maxHeight)) {
            var y = 0
            placed.forEachIndexed { index, part ->
                val x = if (center) (wide - part.width) / 2 else 0
                part.placeRelativeWithLayer(x, y) {
                    val p = partShown(index, clock.value)
                    alpha = p
                    translationY = (1f - p) * 16.dp.toPx()
                }
                y += part.height + space
            }
        }
    }
}

private object PageScope : ColumnScope {
    override fun Modifier.weight(weight: Float, fill: Boolean): Modifier = this
    override fun Modifier.align(alignment: Alignment.Horizontal): Modifier = this
    override fun Modifier.alignBy(alignmentLine: androidx.compose.ui.layout.VerticalAlignmentLine): Modifier = this
    override fun Modifier.alignBy(alignmentLineBlock: (Measured) -> Int): Modifier = this
}

/** A soft shape where something is about to be, breathing slowly. It fades in, so what loads at once never flashes one. */
@Composable
fun Placeholder(modifier: Modifier, shape: Shape = RoundedCornerShape(14.dp)) {
    val calm = LocalCalm.current
    val here = remember { Animatable(if (calm) 1f else 0f) }
    LaunchedEffect(Unit) { here.animateTo(1f, tween(320, delayMillis = 90, easing = EaseInOut)) }
    val breath by rememberInfiniteTransition(label = "loading").animateFloat(
        0.45f, 1f, infiniteRepeatable(tween(850, easing = EaseInOut), RepeatMode.Reverse), label = "breath",
    )
    Box(modifier.graphicsLayer { alpha = here.value * if (calm) 0.7f else breath }.clip(shape).background(Palette.PlumHigh))
}

/** A line of writing to come: [part] of the width. */
@Composable
fun PlaceholderLine(part: Float, height: Dp = 14.dp, modifier: Modifier = Modifier) =
    Placeholder(modifier.fillMaxWidth(part).height(height), CircleShape)

/** Cards to come, each with a picture or button at its left and two lines. */
@Composable
fun PlaceholderCards(count: Int = 3) {
    repeat(count) {
        GlassCard(Modifier.fillMaxWidth().rise(it)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Placeholder(Modifier.size(44.dp), CircleShape)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PlaceholderLine(0.6f)
                    PlaceholderLine(0.35f, 11.dp)
                }
            }
        }
    }
}

/** Messages to come: theirs at the left, yours at the right, newest at the bottom. */
@Composable
fun PlaceholderChat(modifier: Modifier = Modifier) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom), modifier = modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 12.dp)) {
        for ((mine, wide, high) in BUBBLES) Box(Modifier.fillMaxWidth(), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
            Placeholder(Modifier.width(wide.dp).height(high.dp), RoundedCornerShape(20.dp))
        }
    }
}

private val BUBBLES = listOf(Triple(false, 190, 44), Triple(false, 130, 44), Triple(true, 220, 66), Triple(false, 240, 66), Triple(true, 120, 44), Triple(true, 180, 44))

/** The chat page to come: its header, messages and the box to write in. */
@Composable
fun PlaceholderHome() {
    Column(Modifier.fillMaxSize().background(Palette.Night).padding(top = 48.dp, bottom = 24.dp)) {
        Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PlaceholderLine(0.5f, 30.dp)
            PlaceholderLine(0.3f)
        }
        PlaceholderChat(Modifier.weight(1f))
        Placeholder(Modifier.fillMaxWidth().padding(horizontal = 24.dp).height(48.dp), CircleShape)
    }
}

/** The "Us" page to come: the header with your days, today's question, the moods and the things below. */
@Composable
fun PlaceholderUs() {
    Column(Modifier.fillMaxSize().padding(start = 24.dp, end = 24.dp, top = 64.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PlaceholderLine(0.55f, 34.dp)
        PlaceholderLine(0.35f)
        Placeholder(Modifier.fillMaxWidth().padding(top = 24.dp).height(132.dp), RoundedCornerShape(22.dp))
        Equal(5) { Placeholder(Modifier.weight(1f).aspectRatio(1f), CircleShape) }
        repeat(3) { Equal(2) { Placeholder(Modifier.weight(1f).height(62.dp), RoundedCornerShape(18.dp)) } }
    }
}

/** Mochi's page to come: her name, her, how she is, and the buttons to care for her. */
@Composable
fun PlaceholderPet() {
    Column(
        Modifier.fillMaxSize().padding(start = 24.dp, end = 24.dp, top = 64.dp, bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        PlaceholderLine(0.4f, 30.dp)
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { Placeholder(Modifier.size(190.dp, 240.dp), RoundedCornerShape(95.dp)) }
        Equal(4) { Placeholder(Modifier.weight(1f).height(34.dp)) }
        Equal(3) { Placeholder(Modifier.weight(1f).height(52.dp), CircleShape) }
    }
}

@Composable
private fun Equal(count: Int, one: @Composable RowScope.() -> Unit) =
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) { repeat(count) { one() } }
