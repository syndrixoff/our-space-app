package app.pocketcalc.ui.theme

import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/** What the paper behind everything is, under the doodles. */
enum class Ground { PLAIN, CURTAIN, RULED, HALFTONE, KOLAM, GINGHAM, AIRMAIL, WAVES, SMUDGES }

/** What moves in the air behind a screen. Slow, faint, and on a few frames a second ([Weather]). */
enum class Air { STILL, STARS, RAIN, STEAM, FIREFLIES, BEAM, PETALS, LEAVES, BUBBLES, PLANE, TIDE, TRACE, POP }

/**
 * One theme: its colours, its own set of doodles, its paper, its weather and the pen it's drawn with. [LookBook] has
 * them all. The colours keep the names [Palette] gave them for the first look, whatever colour they are here: "rose"
 * is the main colour, "mint" the second, "butter" the highlighter.
 */
@Immutable
data class Look(
    /** Kept in the settings, so it never changes and is never given to another look. */
    val id: Int,
    val name: String,
    val tagline: String,
    val light: Boolean,
    /** The dark look a light one hands over to after dark, and in disappearing mode. */
    val afterDark: Int = 0,
    val pen: Pen = Pen.INK,
    val ground: Ground = Ground.PLAIN,
    val air: Air = Air.STILL,

    val night: Color,
    val glass: Color,
    val high: Color,
    val hero: Color,
    val divider: Color,
    /** The ink: outlines and edges. */
    val line: Color,
    val text: Color,
    val dim: Color,
    val faint: Color,

    val rose: Color,
    /** Rose as text or a thin line on the background: deeper than the fill on the light looks. */
    val roseText: Color = rose,
    val mint: Color,
    val butter: Color,
    val violet: Color,
    val peach: Color,
    val sky: Color,
    val heart: Color,
    /** Mint as small text on the background. */
    val mintText: Color,
    val danger: Color,
    /** Text and icons on rose, mint, butter and cream: dark in every look. */
    val ink: Color,
    val tealInk: Color = ink,
    val cream: Color,

    /** The wallpaper's doodles: nearly all in [doodle], a few in [doodleTint]. */
    val doodle: Color,
    val doodleTint: Color? = null,
    /** The paper's own pattern ([ground]). */
    val groundInk: Color = doodle,
    val doodles: List<String>,

    /** Mochi's room: the wall by day, and the rug. */
    val wall: Color,
    val rug: Color,
) {
    /** Everything words are written on: the background, a doodle on it, cards, bubbles and buttons, panels. */
    private val papers get() = listOf(night, doodle, glass, high, hero)

    /**
     * This look with every colour that is used for words dark or light enough to read on any of its papers
     * ([READABLE], the usual accessibility limit). A colour that already is stays exactly as drawn.
     */
    internal fun readable(): Look = copy(
        dim = readable(dim, papers, text),
        faint = readable(faint, papers, text),
        roseText = readable(roseText, papers, text),
        mintText = readable(mintText, papers, text),
        // Errors also stand on a tint of their own colour (FormMessage).
        danger = readable(danger, papers + papers.map { mix(it, danger, 0.12f) }, text),
    )

    /** Butter as a line or as text: on light paper the yellow itself is too pale to read,
     *  so it deepens to amber. */
    val butterLine: Color = readable(if (light) Color(0xFF9C6200) else butter, papers, text)

    /** Hearts and confetti thrown across the screen. */
    val sparks: List<Color> = listOf(heart, butter, rose, mint, heart, rose)
}

/** How far apart two colours are in brightness, from 1 (the same) to 21 (black on white). */
internal fun contrast(a: Color, b: Color): Float {
    val x = a.luminance() + 0.05f
    val y = b.luminance() + 0.05f
    return if (x > y) x / y else y / x
}

internal const val READABLE = 4.5f

/** [color], moved towards [text] just far enough to be read on all of [papers]. */
internal fun readable(color: Color, papers: List<Color>, text: Color): Color {
    var t = 0f
    while (t < 1f) {
        val tried = mix(color, text, t)
        if (papers.all { contrast(tried, it) >= READABLE }) return tried
        t += 0.04f
    }
    return text
}

/** [a] mixed with [b]: 0 is all [a], 1 all [b]. */
internal fun mix(a: Color, b: Color, t: Float) = Color(
    red = a.red + (b.red - a.red) * t,
    green = a.green + (b.green - a.green) * t,
    blue = a.blue + (b.blue - a.blue) * t,
    alpha = a.alpha + (b.alpha - a.alpha) * t,
)

/** Which look is shown: the light one, the dark one, or whichever the phone is set to. */
enum class Mode(val label: String) { SYSTEM("System"), LIGHT("Light"), DARK("Dark") }

/** Whether the dark look is shown. [byTime], the clock decides alone. */
internal fun isDark(mode: Mode, byTime: Boolean, phoneDark: Boolean, evening: Boolean): Boolean = when {
    byTime -> evening
    mode == Mode.SYSTEM -> phoneDark
    else -> mode == Mode.DARK
}

/**
 * The look in use. Everything reads it through [Palette] (and [Pen] shapes through [hand]), and it's Compose state, so
 * picking another repaints the whole app at once.
 */
object Looks {
    // Beside the app's other small settings, under names any calculator might have.
    private const val PREFS = "settings"
    // The one theme there was before the light and dark ones were chosen apart: read once, never written.
    private const val THEME = "theme"
    private const val DAY = "day"
    private const val NIGHT = "night"
    private const val MODE = "mode"
    private const val STYLE = "style"
    private const val AUTO = "auto_dark"
    private const val ACCENT = "accent"
    // What a light phone starts on: Strawberry Milk, whose dark pair is the first look.
    private const val LIGHT_START = 8

    /** Light, dark, or as the phone is. Not asked while [dimsAfterDark] is on. */
    var mode by mutableStateOf(Mode.SYSTEM)
        private set

    /** The look for when it's light. */
    var day by mutableStateOf(LookBook.of(LIGHT_START))
        private set

    // Null until one is picked: then it's the pair of the light one.
    private var chosenNight by mutableStateOf<Look?>(null)

    /** The look for when it's dark. */
    val night: Look get() = chosenNight ?: LookBook.of(day.afterDark)

    /** Whether it's the dark one's turn. */
    val dark: Boolean get() = isDark(mode, dimsAfterDark, phoneDark, evening)

    /** The look in use, before the main colour. [now] may differ: disappearing mode is always dark. */
    val picked: Look get() = if (dark) night else day

    /** Whether the phone is set to dark: read at [load], then kept up to date by [AppTheme]. */
    internal var phoneDark by mutableStateOf(true)

    /** The pen you picked, or null for whichever each look comes with. */
    var pen by mutableStateOf<Pen?>(null)
        private set

    /** The main colour you picked, or null for each look's own. */
    var accent by mutableStateOf<MainColor?>(null)
        private set

    // The look in use with the accent in it: read for every colour drawn, so it's made once.
    @Volatile private var tinted: Triple<Look, MainColor, Look>? = null

    /** By the clock: the light look by day, the dark one from the evening on. It overrules [mode]. */
    var dimsAfterDark by mutableStateOf(false)
        private set

    /** Set by [AppTheme], a minute at a time. */
    internal var evening by mutableStateOf(false)

    // How many screens want the lights off just now (disappearing mode).
    private var lightsOff by mutableIntStateOf(0)

    val now: Look
        get() {
            val look = if (lightsOff > 0) night else picked
            val color = accent ?: return look
            tinted?.let { (from, with, made) -> if (from === look && with == color) return made }
            return look.with(color).also { tinted = Triple(look, color, it) }
        }

    val hand: Pen get() = pen ?: now.pen

    fun load(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val before = if (prefs.contains(THEME)) LookBook.of(prefs.getInt(THEME, 0)) else null
        day = (if (prefs.contains(DAY)) LookBook.of(prefs.getInt(DAY, 0)) else before)?.takeIf { it.light } ?: LookBook.of(LIGHT_START)
        chosenNight = (if (prefs.contains(NIGHT)) LookBook.of(prefs.getInt(NIGHT, 0)) else before)?.takeIf { !it.light }
        mode = Mode.entries.getOrNull(prefs.getInt(MODE, -1)) ?: when (before?.light) {
            null -> Mode.SYSTEM
            true -> Mode.LIGHT
            false -> Mode.DARK
        }
        phoneDark = isDark(context.resources.configuration)
        pen = Pen.entries.getOrNull(prefs.getInt(STYLE, -1))
        dimsAfterDark = prefs.getBoolean(AUTO, false)
        accent = MainColor.entries.getOrNull(prefs.getInt(ACCENT, -1))
    }

    /** A phone that doesn't say keeps the first look. */
    internal fun isDark(config: Configuration) = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_NO

    /** Uses [look] when it's light or dark, whichever it is. With a fixed [mode] that also turns to it. */
    fun pick(context: Context, look: Look) {
        if (look.light) day = look else chosenNight = look
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(if (look.light) DAY else NIGHT, look.id).apply()
        if (!dimsAfterDark && mode != Mode.SYSTEM) turn(context, if (look.light) Mode.LIGHT else Mode.DARK)
    }

    fun turn(context: Context, mode: Mode) {
        this.mode = mode
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(MODE, mode.ordinal).apply()
    }

    fun use(context: Context, pen: Pen?) {
        this.pen = pen
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(STYLE, pen?.ordinal ?: -1).apply()
    }

    fun paint(context: Context, accent: MainColor?) {
        this.accent = accent
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(ACCENT, accent?.ordinal ?: -1).apply()
    }

    fun dimAfterDark(context: Context, on: Boolean) {
        dimsAfterDark = on
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(AUTO, on).apply()
    }

    internal fun lightsOut() { lightsOff++ }
    internal fun lightsOn() { lightsOff-- }
}
