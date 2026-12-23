package app.pocketcalc.ui.theme

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.runtime.getValue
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

/** A light tick under the finger for taps, a firmer one for confirmations. */
fun View.tick() = performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)

fun View.thump() = performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)

/**
 * Clickable that feels physical: it sinks a little while pressed and springs back, with a haptic
 * tick. Use it for anything that should feel like a button.
 */
fun Modifier.press(enabled: Boolean = true, scale: Float = 0.94f, onClick: () -> Unit): Modifier = composed {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val view = LocalView.current
    val s by animateFloatAsState(
        if (pressed && enabled) scale else 1f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "press",
    )
    this
        .graphicsLayer {
            scaleX = s
            scaleY = s
        }
        .clickable(interactionSource = interaction, indication = null, enabled = enabled) {
            view.tick()
            onClick()
        }
}

/** A frosted card: translucent plum with a hairline of light around it. */
@Composable
fun GlassCard(modifier: Modifier = Modifier, padding: Dp = 18.dp, content: @Composable ColumnScope.() -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier
            .clip(RoundedCornerShape(26.dp))
            .background(Palette.Glass)
            .border(1.dp, Palette.Stroke, RoundedCornerShape(26.dp))
            .padding(padding),
        content = content,
    )
}

/** The main action on a screen: a rose-to-violet pill. */
@Composable
fun PrimaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(54.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(RoundedCornerShape(27.dp))
            .background(if (enabled) LoveGradient else SolidColor(Palette.PlumHigh))
            .press(enabled, onClick = onClick)
            .padding(horizontal = 24.dp),
    ) { Text(text, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold) }
}

/** A quieter action: glass pill with an outline. */
@Composable
fun SecondaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, color: Color = Palette.Text, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(50.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(RoundedCornerShape(25.dp))
            .background(Palette.Glass)
            .border(1.dp, Palette.Stroke, RoundedCornerShape(25.dp))
            .press(enabled, onClick = onClick)
            .padding(horizontal = 20.dp),
    ) { Text(text, color = color, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
}

/** A round icon button. */
@Composable
fun RoundIcon(
    icon: ImageVector,
    description: String,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    background: Brush = SolidColor(Palette.Glass),
    tint: Color = Palette.Text,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(background)
            .border(1.dp, Palette.Stroke, CircleShape)
            .press(scale = 0.88f, onClick = onClick),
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
        Text(title, color = Palette.Text, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.weight(1f))
        trailing()
    }
}

/** A small section label above a group of settings or cards. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(), color = Palette.TextFaint, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp, modifier = modifier.padding(start = 6.dp))
}
