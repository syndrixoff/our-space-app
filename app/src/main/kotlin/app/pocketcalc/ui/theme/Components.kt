package app.pocketcalc.ui.theme

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.spring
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
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/** A light tick under the finger for taps, a firmer one for confirmations. */
fun View.tick() = performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)

fun View.thump() = performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)

/**
 * Clickable that feels physical, as in the design: pressed, it sinks to 0.9 with a slight tilt in 70 ms; let go, it
 * springs back on a real spring, past its size and settling, and its [ink] lines redraw. A light haptic tick on every
 * tap. The click fires at once: none of this delays it, and a new press takes over from wherever the last one was,
 * at whatever speed it was moving.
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
                is PressInteraction.Press -> launch { sunk.animateTo(1f, tween(PRESS_MS, easing = EaseInOut)) }
                is PressInteraction.Release, is PressInteraction.Cancel -> launch {
                    // A quick tap still dips all the way before springing back.
                    if (sunk.value < 1f) sunk.animateTo(1f, tween(((1f - sunk.value) * PRESS_MS).toInt(), easing = EaseInOut))
                    sunk.animateTo(0f, PressSpring)
                }
            }
        }
    }
    // The click sits outside the shrinking layer, so the tap area stays full size: a finger near the edge isn't
    // "slid off" the button as it sinks under it.
    this
        .clickable(interactionSource = interaction, indication = null, enabled = enabled) {
            view.tick()
            onClick()
            if (!calm) ink?.redraw()
        }
        .graphicsLayer {
            val s = sunk.value
            scaleX = 1f - (1f - PRESS_SCALE) * s
            scaleY = scaleX
            rotationZ = PRESS_TILT * s
        }
}

/** The release: about as springy as the design's curve (a quarter past, settled in ~450 ms), but a real spring. */
private val PressSpring = spring<Float>(dampingRatio = 0.4f, stiffness = 500f)

/** A card: a plum surface with a faint hand-drawn edge, as everything in the design is drawn. */
@Composable
fun GlassCard(modifier: Modifier = Modifier, padding: Dp = 24.dp, content: @Composable ColumnScope.() -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier
            .inkCard(Palette.Glass, InkCream.copy(alpha = 0.55f), radius = 22f, seed = 91)
            .padding(padding),
        content = content,
    )
}

/** The main action on a screen: a hand-drawn pink pill, its brush lettering dark, its outline redrawn on a tap. */
@Composable
fun PrimaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, icon: ImageVector? = null, onClick: () -> Unit) {
    val ink = rememberInk()
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(54.dp)
            .press(enabled, ink = ink, onClick = onClick)
            .inkShape(if (enabled) Palette.Rose else Palette.PlumHigh, if (enabled) InkCream else InkCream.copy(alpha = 0.3f), ink, 27.dp, seed = text.hashCode())
            .padding(horizontal = 24.dp),
    ) { Labelled(text, icon, if (enabled) Palette.Ink else Palette.TextFaint, 25.sp) }
}

/** A button's words, with an icon before them if it has one. */
@Composable
private fun Labelled(text: String, icon: ImageVector?, color: Color, size: TextUnit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            Icon(icon, null, tint = color, modifier = Modifier.size(20.dp))
            Box(Modifier.size(8.dp))
        }
        Text(text, color = color, fontSize = size, fontFamily = Hand, maxLines = 1)
    }
}

/** A quieter action: a hand-drawn plum pill. */
@Composable
fun SecondaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, icon: ImageVector? = null, color: Color = Palette.Text, onClick: () -> Unit) {
    val ink = rememberInk()
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(50.dp)
            .press(enabled, ink = ink, onClick = onClick)
            .inkShape(Palette.PlumHigh, if (enabled) InkCream else InkCream.copy(alpha = 0.3f), ink, 25.dp, seed = text.hashCode() + 7)
            .padding(horizontal = 20.dp),
    ) { Labelled(text, icon, if (enabled) color else Palette.TextFaint, 23.sp) }
}

/** A round icon button, drawn in ink like the design's. */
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
    val ink = rememberInk()
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .press(ink = ink, onClick = onClick)
            .then(
                if (background is SolidColor) Modifier.inkShape(background.value, InkCream, ink, size / 2, seed = description.hashCode())
                else Modifier.clip(CircleShape).background(background),
            ),
    ) { Icon(icon, description, tint = tint, modifier = Modifier.size(size * 0.48f)) }
}

/** The bar at the top of a secondary screen: back arrow and title. */
@Composable
fun ScreenTitle(title: String, onBack: (() -> Unit)?, modifier: Modifier = Modifier, sides: Dp = 24.dp, trailing: @Composable () -> Unit = {}) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier.fillMaxWidth().rise(0).padding(horizontal = sides, vertical = 8.dp)) {
        if (onBack != null) {
            RoundIcon(AppIcons.Back, "Back", size = 44.dp, onClick = onBack)
            Box(Modifier.size(12.dp))
        }
        Text(title, color = Palette.Text, fontSize = 36.sp, lineHeight = 38.sp, fontFamily = Hand, modifier = Modifier.weight(1f))
        trailing()
    }
}

/** A section's name, 32 dp under the group before it (this and the page's own gap), above a group of settings or cards, in the design's brush lettering. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier, above: Dp = 16.dp, icon: ImageVector? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier.padding(top = above)) {
        if (icon != null) {
            Icon(icon, null, tint = Palette.TextDim, modifier = Modifier.size(20.dp))
            Box(Modifier.size(8.dp))
        }
        Text(text, color = Palette.TextDim, fontSize = 22.sp, lineHeight = 24.sp, fontFamily = Hand)
    }
}
