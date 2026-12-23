package app.pocketcalc.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration

/**
 * Chat formatting, as people already type it: *bold*, _italic_, ~strike~ and `mono` (or ```mono```). The markers are
 * hidden and the text styled; only for showing a message, never changing what's sent or stored. A marker counts only
 * at a word's edge and never across a line, so "2*3*4", snake_case or a lone * stay as typed.
 */
object ChatFormat {
    enum class Style { BOLD, ITALIC, STRIKE, MONO }

    /** What [text] shows: plain runs and styled runs, markers removed. Pure, so it's tested off the phone. */
    data class Run(val text: String, val styles: Set<Style>)

    fun runs(text: String): List<Run> {
        val out = ArrayList<Run>()
        parse(text, 0, text.length, emptySet(), out)
        // Neighbouring runs with the same styles become one.
        val merged = ArrayList<Run>()
        for (run in out) {
            val last = merged.lastOrNull()
            if (last != null && last.styles == run.styles) merged[merged.size - 1] = Run(last.text + run.text, run.styles) else merged += run
        }
        return merged
    }

    fun annotated(text: String): AnnotatedString = buildAnnotatedString {
        for (run in runs(text)) {
            if (run.styles.isEmpty()) {
                append(run.text)
                continue
            }
            val style = SpanStyle(
                fontWeight = if (Style.BOLD in run.styles) FontWeight.ExtraBold else null,
                fontStyle = if (Style.ITALIC in run.styles) FontStyle.Italic else null,
                textDecoration = if (Style.STRIKE in run.styles) TextDecoration.LineThrough else null,
                fontFamily = if (Style.MONO in run.styles) FontFamily.Monospace else null,
            )
            pushStyle(style)
            append(run.text)
            pop()
        }
    }

    private fun parse(text: String, start: Int, end: Int, styles: Set<Style>, out: MutableList<Run>) {
        val plain = StringBuilder()
        fun flush() {
            if (plain.isNotEmpty()) {
                out += Run(plain.toString(), styles)
                plain.clear()
            }
        }
        var i = start
        while (i < end) {
            val c = text[i]
            val style = STYLES[c]
            if (style != null && Style.MONO !in styles && opens(text, i, start, end)) {
                // ```block``` first, then the single markers.
                val fence = c == '`' && text.startsWith("```", i) && i + 3 < end
                val marker = if (fence) 3 else 1
                val close = closing(text, i + marker, end, c, marker)
                if (close > i + marker) {
                    flush()
                    if (style == Style.MONO) out += Run(text.substring(i + marker, close), styles + Style.MONO)
                    else parse(text, i + marker, close, styles + style, out)
                    i = close + marker
                    continue
                }
            }
            plain.append(c)
            i++
        }
        flush()
    }

    /** A marker opens at a word's start: nothing or a non-letter before it, and no space right after it. */
    private fun opens(text: String, at: Int, start: Int, end: Int): Boolean {
        if (at + 1 >= end || text[at + 1].isWhitespace()) return false
        return at == start || !text[at - 1].isLetterOrDigit()
    }

    /** Where the matching closing marker starts, or -1: on the same line, after a non-space, ending a word. */
    private fun closing(text: String, from: Int, end: Int, c: Char, marker: Int): Int {
        var j = from
        while (j + marker <= end) {
            val ch = text[j]
            if (ch == '\n') return -1
            if (ch == c && (marker == 1 || text.startsWith("```", j)) && j > from && !text[j - 1].isWhitespace()) {
                val after = j + marker
                if (after >= end || !text[after].isLetterOrDigit()) return j
            }
            j++
        }
        return -1
    }

    private val STYLES = mapOf('*' to Style.BOLD, '_' to Style.ITALIC, '~' to Style.STRIKE, '`' to Style.MONO)
}
