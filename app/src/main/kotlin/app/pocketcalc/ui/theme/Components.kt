package app.pocketcalc.ui.theme

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/** A light tick under the finger for taps, a firmer one for confirmations. */
fun View.tick() = performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)

fun View.thump() = performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)

/**
 * Clickable that feels physical, as in the design: pressed, it sinks to 0.9 with a slight tilt in 70 ms; let go, it
 * springs back past its size and settles, and its [ink] lines redraw. A light haptic tick on every tap. The click
 * fires at once: none of this delays it, and a new press takes over from wherever the last one was.
 */
fun Modifier.press(enabled: Boolean = true, ink: Ink? = null, onClick: () -> Unit): Modifier = composed {
    val interaction = remember { MutableInteractionSource() }
    val view = LocalView.current
    val calm = LocalCalm.current
    // 0 at rest, 1 pressed in; past 0 on the way back.
    val sunk = remember { Animatable(0f) }
    LaunchedEffect(interaction, calm) {
        if (calm) return@LaunchedEffect
        interaction.interactions.collect { event ->
            when (event) {
                is PressInteraction.Press -> launch { sunk.animateTo(1f, tween(PRESS_MS, easing = LinearEasing)) }
                is PressInteraction.Release, is PressInteraction.Cancel -> launch {
                    // A quick tap still dips all the way before springing back.
                    if (sunk.value < 1f) sunk.animateTo(1f, tween(((1f - sunk.value) * PRESS_MS).toInt(), easing = LinearEasing))
                    sunk.animateTo(0f, tween(RELEASE_MS, easing = SpringBack))
                }
            }
        }
    }
    this
        .graphicsLayer {
            val s = sunk.value
            scaleX = 1f - (1f - PRESS_SCALE) * s
            scaleY = scaleX
            rotationZ = PRESS_TILT * s
        }
        .clickable(interactionSource = interaction, indication = null, enabled = enabled) {
            view.tick()
            onClick()
            if (!calm) ink?.redraw()
        }
}

/** A card: a flat, rounded plum surface. */
@Composable
fun GlassCard(modifier: Modifier = Modifier, padding: Dp = 18.dp, content: @Composable ColumnScope.() -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier
            .clip(RoundedCornerShape(26.dp))
            .background(Palette.Glass)
            .padding(padding),
        content = content,
    )
}

/** The main action on a screen: a pink pill with dark text. */
@Composable
fun PrimaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(54.dp)
            .press(enabled, onClick = onClick)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(RoundedCornerShape(27.dp))
            .background(if (enabled) LoveGradient else SolidColor(Palette.PlumHigh))
            .padding(horizontal = 24.dp),
    ) { Text(text, color = if (enabled) Palette.Ink else Palette.Text, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, fontFamily = Baloo) }
}

/** A quieter action: a raised plum pill. */
@Composable
fun SecondaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, color: Color = Palette.Text, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(50.dp)
            .press(enabled, onClick = onClick)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(RoundedCornerShape(25.dp))
            .background(Palette.PlumHigh)
            .padding(horizontal = 20.dp),
    ) { Text(text, color = color, fontSize = 17.sp, fontWeight = FontWeight.Bold, fontFamily = Baloo) }
}

/** A round icon button. */
@Composable
fun RoundIcon(
    icon: ImageVector,
    description: String,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    background: Brush = SolidColor(Palette.PlumHigh),
    tint: Color = Palette.Text,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .press(onClick = onClick)
            .clip(CircleShape)
            .background(background),
    ) { Icon(icon, description, tint = tint, modifier = Modifier.size(size * 0.48f)) }
}

/** The bar at the top of a secondary screen: back arrow and title. */
@Composable
fun ScreenTitle(title: String, onBack: (() -> Unit)?, modifier: Modifier = Modifier, trailing: @Composable () -> Unit = {}) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        if (onBack != null) {
            RoundIcon(AppIcons.Back, "Back", size = 42.dp, onClick = onBack)
            Box(Modifier.size(12.dp))
        }
        Text(title, color = Palette.Text, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, fontFamily = Baloo, modifier = Modifier.weight(1f))
        trailing()
    }
}

/** A small section label above a group of settings or cards. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(), color = Palette.TextFaint, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp, modifier = modifier.padding(start = 6.dp))
}
