package app.pocketcalc.ui

import androidx.compose.animation.core.EaseInOut
import app.pocketcalc.ui.theme.HeartBurst
import app.pocketcalc.together.Touches
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.pocketcalc.call.CallState
import app.pocketcalc.call.Calls
import app.pocketcalc.data.Session
import app.pocketcalc.media.VoiceRecorder
import app.pocketcalc.mind.Finder
import app.pocketcalc.mind.Indexing
import app.pocketcalc.data.Backup
import app.pocketcalc.mind.Mind
import app.pocketcalc.pet.PetModelHost
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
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
import app.pocketcalc.ui.theme.InkCream
import app.pocketcalc.ui.theme.InkIcon
import app.pocketcalc.ui.theme.InkIcons
import app.pocketcalc.ui.theme.LocalCalm
import app.pocketcalc.ui.theme.Looks
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.Wobble
import app.pocketcalc.ui.theme.pennedEdge
import app.pocketcalc.ui.theme.press
import app.pocketcalc.ui.theme.rememberInk
import app.pocketcalc.ui.theme.wobblyLine
import app.pocketcalc.ui.theme.wobblyPath
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.draw.drawWithCache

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
 * direction you move; the keyboard slides over the bar, which stays where it is. The pet's tab carries
 * the pet's name, and by day, on a light look, the bar turns cream over her room to match it.
 */
@Composable
fun Home(tab: Tab, onTab: (Tab) -> Unit, page: @Composable (Tab) -> Unit) {
    BackHandler(enabled = tab != Tab.CHAT) { onTab(Tab.CHAT) }
    // Pages run a little way under the bar, behind its hand-drawn top edge.
    val bottom = BarHeight - BarEdge + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    // The pet's name for her tab, read again whenever the tab changes or something is shared (she may have been adopted or renamed).
    var petName by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    LaunchedEffect(tab) {
        // Right after a restart it may still be starting, so this waits for it.
        val messenger = withContext(Dispatchers.IO) { runCatching { Session.messenger(context) }.getOrNull() } ?: return@LaunchedEffect
        suspend fun read() {
            petName = withContext(Dispatchers.IO) {
                runCatching { PetLogic.state(messenger.petEvents(), System.currentTimeMillis(), ZoneId.systemDefault())?.name }.getOrNull()
            }
        }
        read()
        messenger.shared.collect { read() }
    }
    // Only over her room: before there's a pet, that tab is a page like any other.
    val sunny = Palette.light && tab == Tab.PET && petName != null && Daylight.isDay(LocalTime.now().hour)
    Box(Modifier.fillMaxSize().background(Palette.Night)) {
        AnimatedContent(
            targetState = tab,
            transitionSpec = {
                val direction = if (targetState.ordinal > initialState.ordinal) 1 else -1
                (slideInHorizontally(tween(200)) { it * direction / 8 } + fadeIn(tween(140))) togetherWith
                    (slideOutHorizontally(tween(200)) { -it * direction / 8 } + fadeOut(tween(90)))
            },
            label = "tabs",
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = bottom)
                // A page rises only by what the keyboard takes beyond the bar, so it moves with the keyboard and never jumps.
                .consumeWindowInsets(PaddingValues(bottom = bottom)),
        ) { shown -> page(shown) }
        Box(Modifier.align(Alignment.BottomCenter)) { BottomBar(tab, petName, sunny, onTab) }
        // Your partner thought of you: hearts float up over whatever you're looking at.
        var touchedAt by remember { mutableLongStateOf(0L) }
        LaunchedEffect(Unit) { Touches.received.collect { touchedAt = it } }
        HeartBurst(touchedAt, Modifier.fillMaxSize(), count = 22)
    }
}

/**
 * While the app is open and unlocked, and nobody waits for Mochi: what was said to her aloud and in recorded calls is written
 * down, and, once at launch or when asked in Settings ([Indexing]), she goes through messages she hasn't read yet
 * (Mind.read). A few at a time, only if both partners agreed, and never during a call or a recording.
 */
@Composable
internal fun Remembering() {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(REST_MS)
                withContext(Dispatchers.IO) {
                    runCatching {
                        fun free() = Session.isUnlocked && !Mind.talking && !PetModelHost.busy && !VoiceRecorder.active && !Backup.running && Calls.state.value is CallState.Idle
                        while (isActive && free() && Session.mind(context).writeDownTalk(Session.pet(context).readsChat)) Unit
                        while (isActive && free() && Session.mind(context).writeDownCall()) Unit
                        var read = false
                        while (isActive && free() && Indexing.wanted.value) {
                            if (Session.pet(context).readsChat && Session.mind(context).read()) read = true
                            // Nothing left. If she was interrupted instead, the rest waits until she's free again.
                            else if (free()) Indexing.done()
                        }
                        if (read && !PetModelHost.busy) Finder.close()
                    }
                }
            }
        }
    }
}

private const val REST_MS = 10_000L

/**
 * The bar at the bottom, as in the design: a hand-drawn line along its top, ink icons, and a pink blob behind the
 * selected one that springs in whenever the tab changes.
 */
@Composable
private fun BottomBar(tab: Tab, petName: String?, sunny: Boolean, onTab: (Tab) -> Unit) {
    val calm = LocalCalm.current
    val background by animateColorAsState(if (sunny) Palette.Cream else Palette.Night, tween(200), label = "bar")
    val edge = InkCream
    val blob = remember { Animatable(1f) }
    LaunchedEffect(tab) {
        if (!calm) {
            blob.snapTo(0.2f)
            blob.animateTo(1f, tween(BLOB_MS, easing = EaseInOut))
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
            val draw = pennedEdge(Looks.hand, fill, line, edge, -1f, 1.78.dp.toPx())
            onDrawBehind { draw(background) }
        },
    ) {
        Row(Modifier.fillMaxWidth().height(BarHeight).padding(top = 8.dp)) {
            for (item in Tab.entries) {
                val selected = item == tab
                val ink = rememberInk()
                val idle = Palette.TextDim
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
