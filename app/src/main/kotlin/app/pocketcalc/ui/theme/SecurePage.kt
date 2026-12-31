package app.pocketcalc.ui.theme

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Mochi is already above this page, showing someone through the setup (SetupGuide): no badge, and the page fits under her. */
val LocalGuided = staticCompositionLocalOf { false }

/**
 * The layout every secret-keeping screen shares (codes, passphrases): a glowing badge, a title, a
 * line of explanation and the fields. Scrolls, and stays above the keyboard.
 */
@Composable
fun SecurePage(
    title: String,
    subtitle: String,
    onBack: (() -> Unit)? = null,
    icon: ImageVector = AppIcons.Lock,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (onBack != null) BackHandler(onBack = onBack)
    if (LocalGuided.current) {
        PageColumn(
            center = true, gap = 12.dp,
            modifier = Modifier.fillMaxSize().fadingScroll().padding(horizontal = 24.dp).padding(top = 8.dp, bottom = 24.dp),
        ) {
            Text(title, color = Palette.Text, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center, style = Even)
            Text(subtitle, color = Palette.TextDim, fontSize = 15.sp, textAlign = TextAlign.Center, style = Even)
            content()
            if (onBack != null) TextButton(onClick = onBack) { Text("Back", color = Palette.TextDim, fontSize = 15.sp) }
        }
        return
    }
    GlowBackground {
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            if (onBack != null) ScreenTitle("", onBack)
            PageColumn(
                center = true,
                gap = 16.dp,
                modifier = Modifier
                    .fillMaxSize()
                    .fadingScroll()
                    .padding(horizontal = 24.dp)
                    .padding(top = if (onBack == null) 48.dp else 8.dp, bottom = 32.dp),
            ) {
                Badge(icon)
                Text(title, color = Palette.Text, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center, style = Even)
                Text(subtitle, color = Palette.TextDim, fontSize = 15.sp, textAlign = TextAlign.Center, style = Even)
                Spacer(Modifier.height(8.dp))
                content()
            }
        }
    }
}

/** A gradient badge with a soft halo that breathes. */
@Composable
private fun Badge(icon: ImageVector) {
    val breathe by rememberInfiniteTransition(label = "halo").animateFloat(
        0.85f, 1.1f, infiniteRepeatable(tween(1_800), RepeatMode.Reverse), label = "halo",
    )
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(120.dp)) {
        Canvas(Modifier.fillMaxSize()) {
            val r = size.minDimension / 2 * breathe
            drawCircle(Brush.radialGradient(listOf(Palette.Rose.copy(alpha = 0.35f), Color.Transparent), Offset(size.width / 2, size.height / 2), r), r)
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(72.dp).clip(RoundedCornerShape(24.dp)).background(LoveGradient),
        ) { Icon(icon, null, tint = Palette.OnRose, modifier = Modifier.size(34.dp)) }
    }
}

/** A hand-drawn box around a text field, as in the design, so every input in the app looks the same. [info]: what it's about, and a tip. */
@Composable
fun Field(modifier: Modifier = Modifier, error: Boolean = false, info: Pair<String, String>? = null, content: @Composable () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .inkCard(Palette.GlassHigh, if (error) Palette.Danger else InkCream.copy(alpha = 0.85f), radius = 18f, seed = 77)
            .padding(start = 16.dp, end = if (info == null) 16.dp else 4.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Box(Modifier.weight(1f)) { content() }
        if (info != null) Info(info.second, info.first)
    }
}

/** A message under the fields that slides in and out instead of popping. */
@Composable
fun FormMessage(text: String?, color: Color = Palette.Danger) {
    AnimatedVisibility(text != null, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(color.copy(alpha = 0.12f)).padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Icon(if (color == Palette.Danger) AppIcons.Warning else AppIcons.Info, null, tint = color, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Text(text.orEmpty(), color = color, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/**
 * Shakes sideways, like a locked door rattling, each time [trigger] changes to a new value above 0.
 * Pass a counter of wrong tries.
 */
@Composable
fun Modifier.shake(trigger: Int): Modifier {
    val offset = remember { Animatable(0f) }
    val view = LocalView.current
    LaunchedEffect(trigger) {
        if (trigger <= 0) return@LaunchedEffect
        view.thump()
        for (x in listOf(-16f, 14f, -10f, 7f, -4f, 0f)) offset.animateTo(x, tween(42))
    }
    return graphicsLayer { translationX = offset.value * density }
}
