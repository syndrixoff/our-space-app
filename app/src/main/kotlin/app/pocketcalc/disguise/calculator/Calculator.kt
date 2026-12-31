package app.pocketcalc.disguise.calculator

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/**
 * A real calculator: the cover has to survive someone actually using it.
 *
 * Input uses `+ - × ÷ % ( )` and digits. Evaluation is recursive descent:
 *   expr   := term (('+' | '-') term)*
 *   term   := factor (('×' | '÷') factor)*
 *   factor := '-' factor | primary '%'*
 *   primary:= number | '(' expr ')'
 */
object Calculator {
    private val context = MathContext(34, RoundingMode.HALF_EVEN)
    private val display = MathContext(12, RoundingMode.HALF_EVEN)
    private val hundred = BigDecimal(100)

    /** Throws [ArithmeticException] on division by zero and [IllegalArgumentException] on malformed input. */
    fun evaluate(expression: String): BigDecimal {
        val parser = Parser(expression.filterNot { it.isWhitespace() })
        val value = parser.expr()
        require(parser.atEnd()) { "unexpected input" }
        return value
    }

    fun format(value: BigDecimal): String {
        val rounded = value.round(display).stripTrailingZeros()
        if (rounded.signum() == 0) return "0"
        val magnitude = rounded.precision() - rounded.scale() - 1
        return if (magnitude >= 12 || magnitude < -9) rounded.toString() else rounded.toPlainString()
    }

    /** The one key for both brackets: closes an open one when it can, else opens one. */
    fun bracket(input: String): String {
        val last = input.lastOrNull()
        val closes = unclosed(input) > 0 && last != null && (last.isDigit() || last == ')' || last == '%')
        return press(input, if (closes) ')' else '(')
    }

    /** [input] with its open brackets closed, as "=" takes it. */
    fun closed(input: String): String = input + ")".repeat(unclosed(input))

    private fun unclosed(input: String) = input.count { it == '(' } - input.count { it == ')' }

    private val whole = Regex("(?<![\\d.])\\d{4,}")

    /** For the display: 1234567.8901 as 1,234,567.8901, and the typographic minus. */
    fun shown(input: String): String =
        whole.replace(input) { it.value.reversed().chunked(3).joinToString(",").reversed() }.replace('-', '−')

    /** Applies one key press to the current input, keeping it well-formed as the user types. */
    fun press(input: String, key: Char): String {
        val last = input.lastOrNull()
        return when {
            key.isDigit() -> input + key
            key == '.' -> {
                val currentNumber = input.takeLastWhile { it.isDigit() || it == '.' }
                when {
                    '.' in currentNumber -> input
                    currentNumber.isEmpty() -> input + "0."
                    else -> input + key
                }
            }
            key == '(' -> if (last != null && (last.isDigit() || last == ')' || last == '%')) "$input×(" else input + key
            key == ')' -> if (input.count { it == '(' } > input.count { it == ')' } && last != null && (last.isDigit() || last == ')' || last == '%')) input + key else input
            key == '%' -> if (last != null && (last.isDigit() || last == ')')) input + key else input
            key == '-' -> if (last == '+' || last == '-') input.dropLast(1) + key else input + key
            key in "+×÷" -> when {
                last == null || last == '(' -> input
                last in "+-×÷" -> {
                    val trimmed = input.dropLastWhile { it in "+-×÷" }
                    if (trimmed.isEmpty() || trimmed.last() == '(') input else trimmed + key
                }
                else -> input + key
            }
            else -> input
        }
    }

    private class Parser(private val text: String) {
        private var position = 0

        fun atEnd() = position == text.length

        fun expr(): BigDecimal {
            var value = term()
            while (!atEnd() && text[position] in "+-") {
                val op = text[position++]
                val right = term()
                value = if (op == '+') value.add(right, context) else value.subtract(right, context)
            }
            return value
        }

        private fun term(): BigDecimal {
            var value = factor()
            while (!atEnd() && text[position] in "×÷") {
                val op = text[position++]
                val right = factor()
                value = if (op == '×') {
                    value.multiply(right, context)
                } else {
                    if (right.signum() == 0) throw ArithmeticException("division by zero")
                    value.divide(right, context)
                }
            }
            return value
        }

        private fun factor(): BigDecimal {
            if (!atEnd() && text[position] == '-') {
                position++
                return factor().negate()
            }
            var value = primary()
            while (!atEnd() && text[position] == '%') {
                position++
                value = value.divide(hundred, context)
            }
            return value
        }

        private fun primary(): BigDecimal {
            require(!atEnd()) { "missing operand" }
            if (text[position] == '(') {
                position++
                val value = expr()
                require(!atEnd() && text[position] == ')') { "missing )" }
                position++
                return value
            }
            val start = position
            while (!atEnd() && (text[position].isDigit() || text[position] == '.')) position++
            require(position > start) { "expected a number" }
            return BigDecimal(text.substring(start, position))
        }
    }
}
