package app.pocketcalc.ui.theme

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties

/**
 * A small "i": tapped, it shows [text] in a bubble beside it, until a tap anywhere or Back. For what's good to know. What
 * someone must not miss, like something that can't be undone, stays on the page instead ([Warn]).
 */
@Composable
fun Info(text: String, about: String, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    var closedAt by remember { mutableLongStateOf(0L) }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.size(44.dp).clickable(remember { MutableInteractionSource() }, indication = null) {
            // The tap that closes the bubble may be on the icon itself.
            if (SystemClock.uptimeMillis() - closedAt > 250) open = true
        },
    ) {
        Icon(AppIcons.Info, "About $about", tint = if (open) Palette.RoseText else Palette.TextDim, modifier = Modifier.size(20.dp))
        if (open) {
            fun close() {
                open = false
                closedAt = SystemClock.uptimeMillis()
            }
            // The keyboard stays up, so Back comes to the page and not to the bubble.
            BackHandler(onBack = ::close)
            val density = LocalDensity.current
            val place = remember(density) { with(density) { Beside(4.dp.roundToPx(), 16.dp.roundToPx()) } }
            Popup(place, onDismissRequest = ::close, properties = PopupProperties(focusable = false)) {
                val calm = LocalCalm.current
                val shown = remember { Animatable(if (calm) 1f else 0f) }
                LaunchedEffect(Unit) { shown.animateTo(1f, tween(140, easing = EaseOut)) }
                Box(
                    Modifier
                        .graphicsLayer {
                            alpha = shown.value
                            scaleX = 0.96f + 0.04f * shown.value
                            scaleY = scaleX
                        }
                        .widthIn(max = 300.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .inkCard(Palette.PlumHigh, InkCream, radius = 16f, seed = 33)
                        .padding(16.dp),
                ) { Text(text, color = Palette.Text, fontSize = 14.sp, lineHeight = 20.sp) }
            }
        }
    }
}

/** Under the icon, or over it where there's no room; never past the window's sides. */
internal class Beside(private val gap: Int, private val side: Int) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val x = (anchorBounds.center.x - popupContentSize.width / 2).coerceIn(side, maxOf(side, windowSize.width - side - popupContentSize.width))
        val under = anchorBounds.bottom + gap
        val y = if (under + popupContentSize.height + side <= windowSize.height) under else maxOf(side, anchorBounds.top - gap - popupContentSize.height)
        return IntOffset(x, y)
    }
}

/** Something nobody should miss: always on the page, with a sign beside it. */
@Composable
fun Warn(text: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth()) {
        Icon(AppIcons.Warning, "Warning", tint = Palette.ButterLine, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Text(text, color = Palette.TextDim, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.weight(1f))
    }
}
