package app.pocketcalc.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * A main colour chosen in place of the theme's own: buttons, your messages, switches. [fill] carries dark text; [deep] is
 * the same colour as text on light paper, where the fill is too pale to read.
 */
enum class MainColor(val label: String, val fill: Color, val deep: Color) {
    ROSE("Rose", Color(0xFFFF9DB0), Color(0xFFB82847)),
    CORAL("Coral", Color(0xFFFF9A7D), Color(0xFFA83A1C)),
    AMBER("Amber", Color(0xFFFFC45C), Color(0xFF875000)),
    LIME("Lime", Color(0xFFBFDD6B), Color(0xFF4C6410)),
    MINT("Mint", Color(0xFF7FD9C0), Color(0xFF0F6A57)),
    SKY("Sky", Color(0xFF8CC4FF), Color(0xFF1F5AA8)),
    VIOLET("Violet", Color(0xFFC9ABF2), Color(0xFF6E3FAE)),
}

/** This look with [accent] as its main colour; unchanged for null. */
internal fun Look.with(accent: MainColor?): Look =
    if (accent == null) this else copy(rose = accent.fill, roseText = if (light) accent.deep else accent.fill).readable()
