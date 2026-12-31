package app.pocketcalc.ui.theme

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.background
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.sp
import app.pocketcalc.R
import app.pocketcalc.pet.Daylight
import java.time.LocalTime
import kotlinx.coroutines.delay

/**
 * The private space's colours, from the look in use ([Looks.now]). The names are the first look's, "Plum Evening": a warm
 * plum evening, hand-drawn ink outlines, soft pink, mint and butter yellow, cream text. Every other look fills the same
 * places with its own. Caveat Brush for headings and buttons, Nunito for the rest, in all of them.
 */
object Palette {
    /** Whether the look is a light one. */
    val light get() = Looks.now.light
    /** The background. */
    val Night get() = Looks.now.night
    /** Sheets and panels. */
    val Plum get() = Looks.now.night
    /** Raised things: buttons, bubbles, tiles, round icons. */
    val PlumHigh get() = Looks.now.high
    /** Cards and quiet pills. */
    val Glass get() = Looks.now.glass
    /** Text fields. */
    val GlassHigh get() = Looks.now.high
    /** A screen's top panel (Us). */
    val Hero get() = Looks.now.hero
    /** Dividers. */
    val Line get() = Looks.now.divider
    /** Outlines: barely there, the redesign is flat. */
    val Stroke get() = Looks.now.line.copy(alpha = if (Looks.now.light) 0.16f else 0.08f)
    val Rose get() = Looks.now.rose
    /** Rose for text and thin lines on the background. */
    val RoseText get() = Looks.now.roseText
    /** Text and icons on rose. */
    val OnRose get() = Looks.now.ink
    val Violet get() = Looks.now.violet
    val Peach get() = Looks.now.peach
    val Mint get() = Looks.now.mint
    /** Mint for text on the background. */
    val MintText get() = Looks.now.mintText
    val Sky get() = Looks.now.sky
    /** Errors, as text. */
    val Danger get() = Looks.now.danger
    /** The SOS button: the same red in every look, so it's found without thinking. */
    val Sos = Color(0xFFC42F3E)
    /** Butter yellow: the moods' chosen face, notes and stickers. */
    val Butter get() = Looks.now.butter
    /** Butter as a line or as text on the background. */
    val ButterLine get() = Looks.now.butterLine
    /** A filled heart (reactions, the envelope's seal). */
    val HeartRed get() = Looks.now.heart
    /** Text and icons on mint. */
    val TealInk get() = Looks.now.tealInk
    /** The faint doodles on the wallpaper. */
    val Doodle get() = Looks.now.doodle
    val Text get() = Looks.now.text
    val TextDim get() = Looks.now.dim
    val TextFaint get() = Looks.now.faint
    /** Text and icons on pink, mint and cream. */
    val Ink get() = Looks.now.ink
    /** Text on an [Ink] button. */
    val OnInk get() = if (Looks.now.light) Looks.now.glass else Looks.now.text
    val Cream get() = Looks.now.cream
    /** Pure white on the dark looks, the text colour on the light ones: for what was plain white on the background. */
    val Bright get() = if (Looks.now.light) Looks.now.text else Color.White
}

/** The pink of main buttons and your own messages. (A rose-to-violet gradient before the redesign; flat now.) */
val LoveGradient: Brush get() = SolidColor(Palette.Rose)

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
    fun TextStyle.display() = copy(fontFamily = Hand, fontWeight = FontWeight.Normal, lineBreak = LineBreak.Heading)
    Typography(
        displayLarge = displayLarge.display(), displayMedium = displayMedium.display(), displaySmall = displaySmall.display(),
        headlineLarge = headlineLarge.display(),
        headlineMedium = headlineMedium.display(),
        headlineSmall = headlineSmall.display(),
        titleLarge = titleLarge.display(), titleMedium = titleMedium.round().copy(fontWeight = FontWeight.Bold),
        titleSmall = titleSmall.round(), bodyLarge = bodyLarge.round().copy(fontSize = 16.sp, lineBreak = LineBreak.Paragraph), bodyMedium = bodyMedium.round(),
        bodySmall = bodySmall.round(), labelLarge = labelLarge.round().copy(fontWeight = FontWeight.Bold), labelMedium = labelMedium.round(),
        labelSmall = labelSmall.round(),
    )
}

/** The app's look, and [LocalCalm] for every screen (the phone's "Remove animations"). */
@Composable
fun AppTheme(content: @Composable () -> Unit) {
    // Set to System, the app follows the phone's light or dark, also when it changes while the app is open.
    val phoneDark = Looks.isDark(LocalConfiguration.current)
    SideEffect { Looks.phoneDark = phoneDark }
    // Evening comes while the app is open too.
    LaunchedEffect(Looks.dimsAfterDark) {
        while (true) {
            Looks.evening = !Daylight.isDay(LocalTime.now().hour)
            delay(60_000)
        }
    }
    CompositionLocalProvider(LocalCalm provides rememberCalm()) { Themed(content) }
}

@Composable
private fun Themed(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (Looks.now.light) lightColorScheme(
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
        ) else darkColorScheme(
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
 * The background behind the private screens: the look's paper with its faint doodles, drawn once into their own
 * layer, so nothing redraws but the look's weather, if it has any. [calm] is kept for the screens that ask for it.
 */
@Composable
fun GlowBackground(modifier: Modifier = Modifier, @Suppress("UNUSED_PARAMETER") calm: Boolean = false, content: @Composable BoxScope.() -> Unit) {
    Box(modifier.fillMaxSize().background(Palette.Night)) {
        DoodleWallpaper(Palette.Doodle, seed = 3)
        content()
    }
}
