package app.pocketcalc.disguise.calculator

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import app.pocketcalc.disguise.SecretCode
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private val keys = listOf(
    listOf("C", "⌫", "%", "÷"),
    listOf("7", "8", "9", "×"),
    listOf("4", "5", "6", "−"),
    listOf("1", "2", "3", "+"),
    listOf("( )", "0", ".", "="),
)

/** Laid out and coloured like the calculator Samsung's phones come with, which takes its colours from the wallpaper. */
private class CalcColors(val key: Color, val text: Color, val sign: Color, val equals: Color)

@Composable
private fun calcColors(): CalcColors {
    if (Build.VERSION.SDK_INT < 31) return CalcColors(Color(0xFF171516), Color(0xFFE8E0E1), Color(0xFFA0A9D6), Color(0xFF4957AA))
    val text = colorResource(android.R.color.system_accent1_200)
    return CalcColors(text.copy(alpha = 0.1f).compositeOver(Color.Black), text, colorResource(android.R.color.system_accent3_300), colorResource(android.R.color.system_accent3_600))
}

/**
 * The calculator cover. Typing the secret code and pressing `=` calls [onSecretCode];
 * every other input behaves like an ordinary calculator.
 */
@Composable
fun CalculatorScreen(isSecretCode: suspend (String) -> Boolean, onSecretCode: () -> Unit) {
    val scope = rememberCoroutineScope()
    // A code being checked by the phone's security chip, which can be slow when other apps keep it busy: the
    // calculator shows its result and carries on meanwhile, and any other key means you've moved on.
    var checking by remember { mutableStateOf<Job?>(null) }
    // Internal minus is ASCII '-'; the keypad and display use the typographic '−'.
    var input by rememberSaveable { mutableStateOf("") }
    var result by rememberSaveable { mutableStateOf<String?>(null) }

    fun onKey(label: String) {
        checking?.cancel()
        checking = null
        when (label) {
            "C" -> { input = ""; result = null }
            "⌫" -> { input = input.dropLast(1); result = null }
            "=" -> {
                // Only plain digit strings of a valid length are checked, so normal sums never touch the key.
                val code = input
                if (SecretCode.isValid(code)) {
                    checking = scope.launch {
                        if (isSecretCode(code)) {
                            input = ""
                            result = null
                            onSecretCode()
                        }
                    }
                }
                result = runCatching { Calculator.format(Calculator.evaluate(Calculator.closed(input))) }.getOrElse { "Error" }
            }
            else -> {
                val key = when (label) {
                    "−" -> '-'
                    "( )" -> '('
                    else -> label.single()
                }
                // After a result, an operator continues from it; anything else starts fresh.
                val shown = result
                val base = when {
                    shown == null -> input
                    shown == "Error" || 'E' in shown || key.isDigit() || key == '.' || key == '(' -> ""
                    else -> shown
                }
                input = if (key == '(') Calculator.bracket(base) else Calculator.press(base, key)
                result = null
            }
        }
    }

    val preview = if (result == null && input.any { it in "+-×÷%" }) {
        runCatching { Calculator.format(Calculator.evaluate(Calculator.closed(input))) }.getOrNull()
    } else {
        null
    }

    val colors = calcColors()
    // The phone's own font, as its calculator has: ours would give the cover away.
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding().padding(horizontal = 24.dp, vertical = 12.dp)) {
        // Round where there's room for it, flatter where there isn't (a short or a turned phone).
        val key = min((maxWidth - gap * 3) / 4, (maxHeight * 0.68f - gap * 4) / 5)
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().weight(1f)) {
                val sum = Calculator.shown(input)
                val shown = result
                Line(if (shown == null) sum.ifEmpty { "0" } else Calculator.shown(shown), colors.text, 48.sp, Modifier.align(Alignment.Center).height(64.dp))
                // Under it, what the sum comes to so far; once it's worked out, the sum itself.
                Line(if (shown == null) Calculator.shown(preview.orEmpty()) else sum, colors.text.copy(alpha = 0.6f), 28.sp, Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp).height(40.dp))
            }
            Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                for (row in keys) {
                    Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                        for (label in row) {
                            val sign = label in "÷×−+="
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(key)
                                    .clip(CircleShape)
                                    .background(if (label == "=") colors.equals else if (sign) colors.sign else colors.key)
                                    .clickable { onKey(label) },
                            ) {
                                Text(
                                    label,
                                    color = if (sign) Color.White else colors.text,
                                    fontFamily = FontFamily.Default,
                                    fontSize = if (sign) 40.sp else if (label == "⌫" || label == "( )") 28.sp else 32.sp,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private val gap = 16.dp

/** One line of the display, which writes smaller before it cuts anything off. */
@Composable
private fun Line(text: String, color: Color, size: TextUnit, modifier: Modifier) {
    BasicText(
        text,
        style = TextStyle(color = color, fontFamily = FontFamily.Default, textAlign = TextAlign.End),
        autoSize = TextAutoSize.StepBased(16.sp, size, 2.sp),
        maxLines = 1,
        overflow = TextOverflow.StartEllipsis,
        modifier = modifier.fillMaxWidth(),
    )
}
