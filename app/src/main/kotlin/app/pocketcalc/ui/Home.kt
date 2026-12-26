package app.pocketcalc.ui

import app.pocketcalc.ui.theme.HeartBurst
import app.pocketcalc.together.Touches
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import app.pocketcalc.data.Session
import app.pocketcalc.pet.Daylight
import app.pocketcalc.pet.PetLogic
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketcalc.ui.theme.BLOB_MS
import app.pocketcalc.ui.theme.BlobEasing
import app.pocketcalc.ui.theme.InkCream
import app.pocketcalc.ui.theme.InkIcon
import app.pocketcalc.ui.theme.InkIcons
import app.pocketcalc.ui.theme.LocalCalm
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.Wobble
import app.pocketcalc.ui.theme.press
import app.pocketcalc.ui.theme.rememberInk
import app.pocketcalc.ui.theme.wobblyLine
import app.pocketcalc.ui.theme.wobblyPath
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke

/** The four places of the private space, always one tap away in the bar at the bottom. */
enum class Tab(val label: String, val icon: Array<String>) {
    CHAT("Chat", InkIcons.Chat),
    US("Us", InkIcons.Heart),
    PET("Pet", InkIcons.Paw),
    MAP("Map", InkIcons.Pin),
}

private val BarHeight = 74.dp
private val BarEdge = 5.dp

/**
 * Home: the chat, "Us", the pet and the map, with a bar at the bottom to move between them. Tabs slide in the
 * direction you move; the bar steps aside while the keyboard is up, leaving room to type. The pet's tab carries
 * the pet's name, and by day, while her sunny room shows, the bar turns cream to match it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Home(tab: Tab, onTab: (Tab) -> Unit, page: @Composable (Tab) -> Unit) {
    BackHandler(enabled = tab != Tab.CHAT) { onTab(Tab.CHAT) }
    val bar = !WindowInsets.isImeVisible
    // Pages run a little way under the bar, behind its hand-drawn top edge.
    val bottom = BarHeight - BarEdge + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    // The pet's name for her tab, read again whenever the tab changes (she may have been named or renamed).
    var petName by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(tab) {
        petName = withContext(Dispatchers.IO) {
            runCatching { Session.running()?.let { PetLogic.state(it.petEvents(), System.currentTimeMillis(), ZoneId.systemDefault())?.name } }.getOrNull()
        }
    }
    val sunny = tab == Tab.PET && Daylight.isDay(LocalTime.now().hour)
    Box(Modifier.fillMaxSize().background(Palette.Night)) {
        AnimatedContent(
            targetState = tab,
            transitionSpec = {
                val direction = if (targetState.ordinal > initialState.ordinal) 1 else -1
                (slideInHorizontally(tween(320)) { it * direction / 6 } + fadeIn(tween(260))) togetherWith
                    (slideOutHorizontally(tween(320)) { -it * direction / 6 } + fadeOut(tween(180)))
            },
            label = "tabs",
            modifier = Modifier
                .fillMaxSize()
                .then(if (bar) Modifier.padding(bottom = bottom).consumeWindowInsets(WindowInsets.navigationBars) else Modifier),
        ) { shown -> page(shown) }
        AnimatedVisibility(
            visible = bar,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) { BottomBar(tab, petName, sunny, onTab) }
        // Your partner thought of you: hearts float up over whatever you're looking at.
        var touchedAt by remember { mutableLongStateOf(0L) }
        LaunchedEffect(Unit) { Touches.received.collect { touchedAt = it } }
        HeartBurst(touchedAt, Modifier.fillMaxSize(), count = 22)
    }
}

/**
 * The bar at the bottom, as in the design: a hand-drawn line along its top, ink icons, and a pink blob behind the
 * selected one that springs in whenever the tab changes.
 */
@Composable
private fun BottomBar(tab: Tab, petName: String?, sunny: Boolean, onTab: (Tab) -> Unit) {
    val calm = LocalCalm.current
    val background by animateColorAsState(if (sunny) Palette.Cream else Palette.Night, tween(400), label = "bar")
    val edge = if (sunny) DayLine else InkCream
    val blob = remember { Animatable(1f) }
    LaunchedEffect(tab) {
        if (!calm) {
            blob.snapTo(0.2f)
            blob.animateTo(1f, tween(BLOB_MS, easing = BlobEasing))
        }
    }
    Column(
        Modifier.fillMaxWidth().drawWithCache {
            val top = 3.dp.toPx()
            val points = Wobble.line(size.width, 20.dp.toPx(), 1.5.dp.toPx(), seed = 5)
            val line = wobblyLine(points, top)
            val fill = wobblyLine(points, top).apply {
                lineTo(size.width, size.height)
                lineTo(0f, size.height)
                close()
            }
            val stroke = Stroke(width = 1.78.dp.toPx(), cap = StrokeCap.Round)
            onDrawBehind {
                drawPath(fill, background)
                drawPath(line, edge, style = stroke)
            }
        },
    ) {
        Row(Modifier.fillMaxWidth().height(BarHeight).padding(top = 6.dp)) {
            for (item in Tab.entries) {
                val selected = item == tab
                val ink = rememberInk()
                val idle = if (sunny) DayIdle else TabIdle
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .press(ink = ink) { if (!selected) onTab(item) },
                ) {
                    Box(contentAlignment = Alignment.TopCenter, modifier = Modifier.fillMaxWidth().height(43.dp)) {
                        if (selected) {
                            Spacer(
                                Modifier
                                    .size(62.dp, 42.dp)
                                    .graphicsLayer {
                                        scaleX = blob.value
                                        scaleY = blob.value
                                    }
                                    .drawWithCache {
                                        val shape = wobblyPath(Wobble.closed(size.width, size.height, size.height / 2f, 13.dp.toPx(), 2.4.dp.toPx(), seed = 11 + item.ordinal))
                                        onDrawBehind { drawPath(shape, Palette.Rose) }
                                    },
                            )
                        }
                        InkIcon(item.icon, if (selected) Palette.Ink else idle, ink, Modifier.padding(top = 8.dp), size = 27.dp, first = 0)
                    }
                    Text(
                        if (item == Tab.PET) petName ?: item.label else item.label,
                        color = if (!selected) idle else if (sunny) Palette.Ink else Palette.Text,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
        }
        Spacer(Modifier.navigationBarsPadding())
    }
}

// Unselected tabs, on the dark bar and on the cream one over Mochi's sunny room.
private val TabIdle = Color(0xFFDCC6D6)
private val DayIdle = Color(0xFF6B4660)
private val DayLine = Color(0xFFE3C6BA)
