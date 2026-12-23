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
import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketcalc.ui.theme.AppIcons
import app.pocketcalc.ui.theme.LoveGradient
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.tick

/** The four places of the private space, always one tap away in the dock. */
enum class Tab(val label: String, val icon: ImageVector) {
    CHAT("Chat", AppIcons.Chat),
    US("Us", AppIcons.Heart),
    PET("Pet", AppIcons.Paw),
    MAP("Map", AppIcons.Pin),
}

private val DockHeight = 64.dp
private val DockGap = 14.dp

/**
 * Home: the chat, "Us", the pet and the map, with a floating dock to move between them. Tabs slide in
 * the direction you move; the dock steps aside while the keyboard is up, leaving room to type.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Home(tab: Tab, onTab: (Tab) -> Unit, page: @Composable (Tab) -> Unit) {
    BackHandler(enabled = tab != Tab.CHAT) { onTab(Tab.CHAT) }
    val dock = !WindowInsets.isImeVisible
    val bottom = DockHeight + DockGap * 2 + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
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
                .then(if (dock) Modifier.padding(bottom = bottom).consumeWindowInsets(WindowInsets.navigationBars) else Modifier),
        ) { shown -> page(shown) }
        AnimatedVisibility(
            visible = dock,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) { Dock(tab, onTab) }
        // Your partner thought of you: hearts float up over whatever you're looking at.
        var touchedAt by remember { mutableLongStateOf(0L) }
        LaunchedEffect(Unit) { Touches.received.collect { touchedAt = it } }
        HeartBurst(touchedAt, Modifier.fillMaxSize(), count = 22)
    }
}

@Composable
private fun Dock(tab: Tab, onTab: (Tab) -> Unit) {
    val view = LocalView.current
    BoxWithConstraints(
        Modifier
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = DockGap)
            .fillMaxWidth()
            .height(DockHeight)
            .clip(RoundedCornerShape(32.dp))
            .background(Palette.GlassHigh)
            .border(1.dp, Palette.Stroke, RoundedCornerShape(32.dp)),
    ) {
        val slot = maxWidth / Tab.entries.size
        // The lit pill glides to the chosen tab.
        val x by animateDpAsState(slot * tab.ordinal, spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow), label = "dock")
        Box(
            Modifier
                .offset(x = x)
                .width(slot)
                .fillMaxHeight()
                .padding(6.dp)
                .clip(RoundedCornerShape(26.dp))
                .background(LoveGradient),
        )
        Row(Modifier.fillMaxSize()) {
            for (item in Tab.entries) {
                val selected = item == tab
                val pop by animateFloatAsState(
                    if (selected) 1.12f else 1f,
                    spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
                    label = "pop",
                )
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
                    modifier = Modifier
                        .width(slot)
                        .fillMaxHeight()
                        .clickable(remember { MutableInteractionSource() }, indication = null) {
                            if (!selected) {
                                view.tick()
                                onTab(item)
                            }
                        },
                ) {
                    Icon(
                        item.icon, item.label,
                        tint = if (selected) Palette.Text else Palette.TextDim,
                        modifier = Modifier.size(22.dp).graphicsLayer {
                            scaleX = pop
                            scaleY = pop
                        },
                    )
                    Text(
                        item.label,
                        color = if (selected) Palette.Text else Palette.TextDim,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    )
                }
            }
        }
    }
}
