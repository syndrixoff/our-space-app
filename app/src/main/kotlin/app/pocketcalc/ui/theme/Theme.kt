package app.pocketcalc.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import android.os.SystemClock
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.pocketcalc.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** The private space's look: a warm night, rose and violet light, and one friendly rounded typeface. */
object Palette {
    val Night = Color(0xFF0D0912)
    val Plum = Color(0xFF181121)
    val PlumHigh = Color(0xFF241A31)
    val Glass = Color(0x991E1629)
    val GlassHigh = Color(0xCC2A2038)
    val Stroke = Color(0x1FFFFFFF)
    val Rose = Color(0xFFFF6B9A)
    val Violet = Color(0xFFA35BFF)
    val Peach = Color(0xFFFFB38A)
    val Mint = Color(0xFF6EE7B7)
    val Sky = Color(0xFF7CC8FF)
    val Danger = Color(0xFFFF5C7A)
    val Text = Color(0xFFF7F0FB)
    val TextDim = Color(0xFFBBADCC)
    val TextFaint = Color(0xFF7D6F8E)
}

/** Rose to violet: buttons, your own messages, the online ring. */
val LoveGradient = Brush.linearGradient(listOf(Palette.Rose, Palette.Violet))

@OptIn(ExperimentalTextApi::class)
private fun nunito(weight: Int) = Font(R.font.nunito, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))

@OptIn(ExperimentalTextApi::class)
val Nunito = FontFamily(nunito(400), nunito(500), nunito(600), nunito(700), nunito(800))

private val Type = Typography().run {
    fun TextStyle.round() = copy(fontFamily = Nunito)
    Typography(
        displayLarge = displayLarge.round(), displayMedium = displayMedium.round(), displaySmall = displaySmall.round(),
        headlineLarge = headlineLarge.round().copy(fontWeight = FontWeight.ExtraBold),
        headlineMedium = headlineMedium.round().copy(fontWeight = FontWeight.ExtraBold),
        headlineSmall = headlineSmall.round().copy(fontWeight = FontWeight.Bold),
        titleLarge = titleLarge.round().copy(fontWeight = FontWeight.Bold), titleMedium = titleMedium.round().copy(fontWeight = FontWeight.Bold),
        titleSmall = titleSmall.round(), bodyLarge = bodyLarge.round().copy(fontSize = 16.sp), bodyMedium = bodyMedium.round(),
        bodySmall = bodySmall.round(), labelLarge = labelLarge.round().copy(fontWeight = FontWeight.Bold), labelMedium = labelMedium.round(),
        labelSmall = labelSmall.round(),
    )
}

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Palette.Rose,
            onPrimary = Color.White,
            secondary = Palette.Violet,
            background = Palette.Night,
            surface = Palette.Plum,
            surfaceVariant = Palette.PlumHigh,
            onSurface = Palette.Text,
            onSurfaceVariant = Palette.TextDim,
            outline = Palette.Stroke,
            error = Palette.Danger,
        ),
        typography = Type,
        content = content,
    )
}

/**
 * The night sky behind the private screens: three soft glows (rose, violet, peach) drifting very
 * slowly. Drawn on the canvas alone, so it costs a redraw, never a re-layout.
 */
@Composable
fun GlowBackground(modifier: Modifier = Modifier, calm: Boolean = false, content: @Composable BoxScope.() -> Unit) {
    // The glows drift so slowly that a few updates a second look the same as 60, for a fraction of the battery:
    // at most about a pixel per step (10 a second when calm, 20 otherwise).
    val period = if (calm) 60_000L else 26_000L
    val step = if (calm) 100L else 50L
    var time by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(period) {
        while (true) {
            time = (SystemClock.uptimeMillis() % period) / period.toFloat()
            delay(step)
        }
    }
    Box(modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(Palette.Night)
            val a = time * 2 * PI
            val r = maxOf(size.width, size.height)
            fun glow(color: Color, x: Float, y: Float, radius: Float, alpha: Float) {
                drawCircle(Brush.radialGradient(listOf(color.copy(alpha = alpha), Color.Transparent), Offset(x, y), radius), radius, Offset(x, y))
            }
            glow(Palette.Rose, size.width * (0.15f + 0.1f * sin(a).toFloat()), size.height * (0.12f + 0.05f * cos(a * 2).toFloat()), r * 0.55f, 0.20f)
            glow(Palette.Violet, size.width * (0.9f + 0.08f * cos(a).toFloat()), size.height * (0.45f + 0.08f * sin(a).toFloat()), r * 0.6f, 0.18f)
            glow(Palette.Peach, size.width * (0.3f + 0.12f * cos(a + 1).toFloat()), size.height * (0.95f + 0.04f * sin(a * 2 + 1).toFloat()), r * 0.5f, 0.10f)
        }
        content()
    }
}
