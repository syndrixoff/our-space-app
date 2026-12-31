package app.pocketcalc.ui.theme

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sqrt

// Laying text out by hand, after ideas from github.com/chenglou/pretext: measure each word once, then place the words
// with plain arithmetic, which is quick enough to do again on every frame.

/** Short centred text whose lines come out about equally long, instead of one word left alone on the last. */
internal val Even: TextStyle @Composable get() = LocalTextStyle.current.copy(lineBreak = LineBreak.Heading)

/**
 * Text no wider than its longest line. Ordinary text that wraps takes all the width it was offered, which leaves a chat
 * bubble with an empty strip at its right.
 */
@Composable
fun SnugText(text: AnnotatedString, style: TextStyle, modifier: Modifier = Modifier) {
    // Set while the text is measured, and read right after: nothing to recompose for.
    val seen = remember { arrayOfNulls<TextLayoutResult>(1) }
    Text(
        text,
        style = style,
        onTextLayout = { seen[0] = it },
        modifier = modifier.layout { measurable, limits ->
            val whole = measurable.measure(limits)
            val lines = seen[0]
            val left = lines?.let { l -> (0 until l.lineCount).minOfOrNull(l::getLineLeft) } ?: 0f
            val right = lines?.let { l -> (0 until l.lineCount).maxOfOrNull(l::getLineRight) } ?: whole.width.toFloat()
            val wide = ceil(right - left).toInt().coerceIn(minOf(limits.minWidth, whole.width), whole.width)
            layout(wide, whole.height) { whole.place(if (wide == whole.width) 0 else -left.toInt(), 0) }
        },
    )
}

/** A word to place: how wide it is, the space after it, and whether a new line has to start after it. */
internal class Word(val width: Float, val space: Float, val ends: Boolean = false)

/** Where each word goes ([x], [y] of its top left), and how high it all is. */
internal class Flowed(val x: FloatArray, val y: FloatArray, val height: Float)

/** Something round in the way of the text. */
internal class Round(val x: Float, val y: Float, val radius: Float)

/**
 * Places [words] in lines of [width], on both sides of [round] where it's in the way. A side narrower than [least] is
 * left empty. A word wider than a whole line gets a line of its own.
 */
internal fun flow(words: List<Word>, width: Float, line: Float, round: Round?, least: Float): Flowed {
    val xs = FloatArray(words.size)
    val ys = FloatArray(words.size)
    var next = 0
    var y = 0f
    while (next < words.size) {
        val sides = sides(width, y, y + line, round, least)
        val row = next
        var ended = false
        for ((from, to) in sides) {
            var x = from
            while (next < words.size && !ended) {
                val word = words[next]
                val fits = x + word.width <= to + 0.5f
                // Alone on a free line it goes in whatever its width: it will fit nowhere else either.
                if (!fits && !(next == row && sides.size == 1 && from == 0f && to == width)) break
                xs[next] = x
                ys[next] = y
                x += word.width + word.space
                ended = word.ends
                next++
            }
            if (ended) break
        }
        y += line
    }
    return Flowed(xs, ys, y)
}

/** The free stretches of a line between [top] and [bottom]. */
private fun sides(width: Float, top: Float, bottom: Float, round: Round?, least: Float): List<Pair<Float, Float>> {
    val whole = listOf(0f to width)
    if (round == null) return whole
    // How far from its middle the line passes, at its nearest.
    val away = when {
        round.y < top -> top - round.y
        round.y > bottom -> round.y - bottom
        else -> 0f
    }
    if (away >= round.radius) return whole
    val half = sqrt(round.radius * round.radius - away * away)
    return listOf(0f to round.x - half, round.x + half to width).filter { (from, to) -> to - from >= least }
}

/** [text] cut where a line may break, in any language; a line end stays with the piece before it. */
internal fun pieces(text: String): List<String> {
    val breaks = java.text.BreakIterator.getLineInstance().apply { setText(text) }
    return buildList {
        var from = breaks.first()
        var to = breaks.next()
        while (to != java.text.BreakIterator.DONE) {
            add(text.substring(from, to))
            from = to
            to = breaks.next()
        }
    }
}

/**
 * [text] that makes room for [thing], a round thing of [size] that can be dragged about in it. Right-to-left text is
 * shown the ordinary way, under it.
 */
@Composable
fun FlowText(text: String, style: TextStyle, size: Dp, modifier: Modifier = Modifier, thing: @Composable () -> Unit) {
    if (java.text.Bidi.requiresBidi(text.toCharArray(), 0, text.length)) {
        Text(text, style = style, modifier = modifier)
        return
    }
    val full = MaterialTheme.typography.bodyLarge.merge(style)
    val measurer = rememberTextMeasurer(cacheSize = 0)
    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val width = constraints.maxWidth.toFloat()
        val wide = with(density) { size.toPx() }
        val line = with(density) { full.lineHeight.toPx() }
        // Each word is measured once. One longer than a line is cut into characters.
        val measured = remember(text, full, width) {
            val seen = HashMap<String, TextLayoutResult>()
            fun measure(s: String) = seen.getOrPut(s) { measurer.measure(s, full, softWrap = false, maxLines = 1) }
            val space = measurer.measure("n n", full).size.width - 2f * measure("n").size.width
            pieces(text).flatMap { piece ->
                val word = piece.trimEnd()
                val gap = piece.substring(word.length)
                val whole = measure(word)
                val ends = '\n' in gap
                val after = space * gap.count { it == ' ' || it == '\t' }
                // An empty line in the letter is a word of no width that ends its line.
                val blanks = List((gap.count { it == '\n' } - 1).coerceAtLeast(0)) { measure("") to Word(0f, 0f, ends = true) }
                val parts = if (whole.size.width <= width) listOf(whole to Word(whole.size.width.toFloat(), after, ends)) else {
                    val letters = java.text.BreakIterator.getCharacterInstance().apply { setText(word) }
                    val cuts = generateSequence(letters.first()) { letters.next().takeIf { it != java.text.BreakIterator.DONE } }.toList()
                    cuts.zipWithNext { a, b -> measure(word.substring(a, b)) }
                        .mapIndexed { i, l -> l to Word(l.size.width.toFloat(), if (i == cuts.size - 2) after else 0f, ends && i == cuts.size - 2) }
                }
                parts + blanks
            }
        }
        val words = remember(measured) { measured.map { it.second } }
        val plain = remember(words, line) { flow(words, width, line, null, 0f).height }
        var at by remember(width) { mutableStateOf(Offset(width - wide / 2, wide / 2 + line / 2)) }
        val placed by remember(words, width, line) {
            derivedStateOf { flow(words, width, line, Round(at.x, at.y, wide / 2 + with(density) { ROOM * this.density }), least = wide * 1.2f) }
        }
        Box(
            Modifier
                .semantics { this.text = AnnotatedString(text) }
                // Read here and while drawing, not in composition: dragging only lays out and draws again.
                .layout { measurable, limits ->
                    val high = ceil(maxOf(placed.height, at.y + wide / 2)).toInt()
                    val whole = measurable.measure(limits.copy(minWidth = limits.maxWidth, minHeight = high, maxHeight = high))
                    layout(whole.width, high) { whole.place(0, 0) }
                }
                .drawBehind {
                    val now = placed
                    measured.forEachIndexed { i, (word, _) -> drawText(word, topLeft = Offset(now.x[i], now.y[i])) }
                },
        ) {
            Box(
                Modifier
                    .offset { IntOffset((at.x - wide / 2).roundToInt(), (at.y - wide / 2).roundToInt()) }
                    .size(size)
                    .pointerInput(width, plain) {
                        detectDragGestures { change, by ->
                            change.consume()
                            at = Offset(
                                (at.x + by.x).coerceIn(wide / 2, maxOf(wide / 2, width - wide / 2)),
                                (at.y + by.y).coerceIn(wide / 2, maxOf(wide / 2, plain)),
                            )
                        }
                    },
            ) { thing() }
        }
    }
}

/** Air between the thing and the words, in dp. */
private const val ROOM = 6f
