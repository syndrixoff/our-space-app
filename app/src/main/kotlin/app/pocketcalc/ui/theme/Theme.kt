package app.pocketcalc.ui.theme

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.background
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.pocketcalc.R

/**
 * The private space's look (the "Our Space" redesign): a warm plum evening, hand-drawn ink outlines, soft pink, mint
 * and butter yellow, cream text; Caveat Brush for headings and buttons, Nunito for the rest.
 */
object Palette {
    /** The background. */
    val Night = Color(0xFF2A1B30)
    /** Sheets and panels. */
    val Plum = Color(0xFF2A1B30)
    /** Raised things: buttons, bubbles, tiles, round icons. */
    val PlumHigh = Color(0xFF46314D)
    /** Cards and quiet pills. */
    val Glass = Color(0xFF3A2942)
    /** Text fields. */
    val GlassHigh = Color(0xFF46314D)
    /** A screen's top panel (Us). */
    val Hero = Color(0xFF4A3450)
    /** Dividers. */
    val Line = Color(0xFF4C3754)
    /** Outlines: barely there, the redesign is flat. */
    val Stroke = Color(0x14FFF3EA)
    val Rose = Color(0xFFFF9DB0)
    val Violet = Color(0xFFC6A2E8)
    val Peach = Color(0xFFF29457)
    val Mint = Color(0xFF7FD6CE)
    /** Mint for text on the dark background. */
    val MintText = Color(0xFF8FE0D8)
    val Sky = Color(0xFF7CC8FF)
    /** Errors, as text. */
    val Danger = Color(0xFFFF8A96)
    /** The SOS button. */
    val Sos = Color(0xFFC42F3E)
    /** Butter yellow: the moods' chosen face, notes and stickers. */
    val Butter = Color(0xFFFFD27A)
    /** A filled heart (reactions, the envelope's seal). */
    val HeartRed = Color(0xFFF0607F)
    /** Text and icons on mint. */
    val TealInk = Color(0xFF12383B)
    /** The faint doodles on the dark screens' wallpaper. */
    val Doodle = Color(0xFF402C49)
    val Text = Color(0xFFFFF3EA)
    val TextDim = Color(0xFFDCC6D6)
    val TextFaint = Color(0xFFA692A3)
    /** Text and icons on pink, mint and cream. */
    val Ink = Color(0xFF3A1428)
    val Cream = Color(0xFFFFF8F1)
}

/** The pink of main buttons and your own messages. (A rose-to-violet gradient before the redesign; flat now.) */
val LoveGradient: Brush = SolidColor(Palette.Rose)

@OptIn(ExperimentalTextApi::class)
private fun nunito(weight: Int) = Font(R.font.nunito, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))

@OptIn(ExperimentalTextApi::class)
val Nunito = FontFamily(nunito(400), nunito(500), nunito(600), nunito(700), nunito(800))

/**
 * The design's hand: Caveat Brush, for headings, big numbers, labels and buttons. It has one weight, so it is always
 * set at [FontWeight.Normal]; asking for bold would only smear it.
 */
val Hand = FontFamily(Font(R.font.caveat_brush, FontWeight.Normal))

private val Type = Typography().run {
    fun TextStyle.round() = copy(fontFamily = Nunito)
    fun TextStyle.display() = copy(fontFamily = Hand, fontWeight = FontWeight.Normal)
    Typography(
        displayLarge = displayLarge.display(), displayMedium = displayMedium.display(), displaySmall = displaySmall.display(),
        headlineLarge = headlineLarge.display(),
        headlineMedium = headlineMedium.display(),
        headlineSmall = headlineSmall.display(),
        titleLarge = titleLarge.display(), titleMedium = titleMedium.round().copy(fontWeight = FontWeight.Bold),
        titleSmall = titleSmall.round(), bodyLarge = bodyLarge.round().copy(fontSize = 16.sp), bodyMedium = bodyMedium.round(),
        bodySmall = bodySmall.round(), labelLarge = labelLarge.round().copy(fontWeight = FontWeight.Bold), labelMedium = labelMedium.round(),
        labelSmall = labelSmall.round(),
    )
}

/** The app's look, and [LocalCalm] for every screen (the phone's "Remove animations"). */
@Composable
fun AppTheme(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalCalm provides rememberCalm()) { Themed(content) }
}

@Composable
private fun Themed(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Palette.Rose,
            onPrimary = Palette.Ink,
            secondary = Palette.Mint,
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
 * The background behind the private screens: the design's plum with its faint doodles, drawn once into their own
 * layer, so nothing redraws. [calm] is kept for the screens that ask for it.
 */
@Composable
fun GlowBackground(modifier: Modifier = Modifier, @Suppress("UNUSED_PARAMETER") calm: Boolean = false, content: @Composable BoxScope.() -> Unit) {
    Box(modifier.fillMaxSize().background(Palette.Night)) {
        DoodleWallpaper(Palette.Doodle, seed = 3)
        content()
    }
}
