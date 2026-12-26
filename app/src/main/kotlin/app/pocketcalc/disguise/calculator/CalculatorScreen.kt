package app.pocketcalc.disguise.calculator

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketcalc.disguise.SecretCode
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private val keys = listOf(
    listOf("AC", "(", ")", "÷"),
    listOf("7", "8", "9", "×"),
    listOf("4", "5", "6", "−"),
    listOf("1", "2", "3", "+"),
    listOf("0", ".", "⌫", "="),
)

private val operatorColor = Color(0xFFFF9800)
private val functionColor = Color(0xFFA5A5A5)
private val digitColor = Color(0xFF333333)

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
            "AC" -> { input = ""; result = null }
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
                result = runCatching { Calculator.format(Calculator.evaluate(input)) }.getOrElse { "Error" }
            }
            else -> {
                val key = if (label == "−") '-' else label.single()
                // After a result, an operator continues from it; anything else starts fresh.
                val shown = result
                val base = when {
                    shown == null -> input
                    shown == "Error" || 'E' in shown || key.isDigit() || key == '.' || key == '(' -> ""
                    else -> shown
                }
                input = Calculator.press(base, key)
                result = null
            }
        }
    }

    val preview = if (result == null && input.any { it in "+-×÷%" }) {
        runCatching { Calculator.format(Calculator.evaluate(input)) }.getOrNull()
    } else {
        null
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .safeDrawingPadding()
            .padding(16.dp),
        verticalArrangement = Arrangement.Bottom,
    ) {
        Text(
            text = input.replace('-', '−').ifEmpty { if (result == null) "0" else "" },
            color = if (result == null) Color.White else Color.Gray,
            fontSize = if (result == null) 56.sp else 28.sp,
            textAlign = TextAlign.End,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = result ?: preview.orEmpty(),
            color = if (result != null) Color.White else Color.Gray,
            fontSize = if (result != null) 56.sp else 28.sp,
            textAlign = TextAlign.End,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
        )
        for (row in keys) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(vertical = 6.dp)) {
                for (label in row) {
                    val color = when (label) {
                        "÷", "×", "−", "+", "=" -> operatorColor
                        "AC", "(", ")" -> functionColor
                        else -> digitColor
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .aspectRatio(1f)
                            .clip(CircleShape)
                            .background(color)
                            .clickable { onKey(label) },
                    ) {
                        Text(label, color = if (color == functionColor) Color.Black else Color.White, fontSize = 30.sp)
                    }
                }
            }
        }
    }
}
