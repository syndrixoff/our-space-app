package app.pocketcalc.ui

import app.pocketcalc.ui.theme.HeartBurst
import app.pocketcalc.together.Touches
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketcalc.ui.theme.AppIcons
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.tick

/** The four places of the private space, always one tap away in the bar at the bottom. */
enum class Tab(val label: String, val icon: ImageVector, val selectedIcon: ImageVector) {
    CHAT("Chat", AppIcons.ChatLine, AppIcons.ChatFilled),
    US("Us", AppIcons.HeartLine, AppIcons.Heart),
    PET("Pet", AppIcons.PawLine, AppIcons.Paw),
    MAP("Map", AppIcons.PinLine, AppIcons.PinFilled),
}

private val BarHeight = 72.dp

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
    val bottom = BarHeight + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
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

@Composable
private fun BottomBar(tab: Tab, petName: String?, sunny: Boolean, onTab: (Tab) -> Unit) {
    val view = LocalView.current
    val background by animateColorAsState(if (sunny) Palette.Cream else Palette.Night, tween(400), label = "bar")
    val active = if (sunny) DayActive else Palette.Rose
    val idle = if (sunny) DayIdle else Palette.TextFaint
    Column(Modifier.fillMaxWidth().background(background).navigationBarsPadding()) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(if (sunny) DayLine else Palette.Line))
        Row(Modifier.fillMaxWidth().height(BarHeight)) {
            for (item in Tab.entries) {
                val selected = item == tab
                val pop by animateFloatAsState(
                    if (selected) 1.1f else 1f,
                    spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
                    label = "pop",
                )
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(remember { MutableInteractionSource() }, indication = null) {
                            if (!selected) {
                                view.tick()
                                onTab(item)
                            }
                        },
                ) {
                    Icon(
                        if (selected) item.selectedIcon else item.icon,
                        item.label,
                        tint = if (selected) active else idle,
                        modifier = Modifier.size(26.dp).graphicsLayer {
                            scaleX = pop
                            scaleY = pop
                        },
                    )
                    Text(
                        if (item == Tab.PET) petName ?: item.label else item.label,
                        color = if (selected) active else idle,
                        fontSize = 14.sp,
                        fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 3.dp, start = 4.dp, end = 4.dp),
                    )
                }
            }
        }
    }
}

// The bar over Mochi's sunny room.
private val DayActive = Color(0xFFA62F55)
private val DayIdle = Color(0xFF6B4660)
private val DayLine = Color(0xFFEFD5CA)
