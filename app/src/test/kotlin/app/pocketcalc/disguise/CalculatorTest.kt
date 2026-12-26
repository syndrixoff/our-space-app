package app.pocketcalc.disguise

import app.pocketcalc.disguise.calculator.Calculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CalculatorTest {
    private fun calc(expression: String) = Calculator.format(Calculator.evaluate(expression))

    private fun type(keys: String) = keys.fold("") { input, key -> Calculator.press(input, key) }

    @Test
    fun respectsPrecedenceAndParentheses() {
        assertEquals("14", calc("2+3×4"))
        assertEquals("20", calc("(2+3)×4"))
        assertEquals("2.5", calc("10÷4"))
        assertEquals("-1", calc("2-3"))
        assertEquals("6", calc("-2×-3"))
    }

    @Test
    fun handlesPercentAndDecimals() {
        assertEquals("0.5", calc("50%"))
        assertEquals("0.3", calc("0.1+0.2"))
        assertEquals("0.333333333333", calc("1÷3"))
    }

    @Test
    fun formatsLargeAndTinyNumbers() {
        assertEquals("1E+15", calc("1000000×1000000000"))
        assertEquals("123456789012", calc("123456789012"))
        assertEquals("0", calc("5-5"))
    }

    @Test
    fun rejectsDivisionByZeroAndMalformedInput() {
        assertThrows(ArithmeticException::class.java) { Calculator.evaluate("1÷0") }
        assertThrows(IllegalArgumentException::class.java) { Calculator.evaluate("2+") }
        assertThrows(IllegalArgumentException::class.java) { Calculator.evaluate("(2") }
        assertThrows(IllegalArgumentException::class.java) { Calculator.evaluate("") }
    }

    @Test
    fun keypadKeepsInputWellFormed() {
        assertEquals("2×", type("2+×"))
        assertEquals("2×-", type("2×-"))
        assertEquals("0.5", type(".5"))
        assertEquals("1.5", type("1.5."))
        assertEquals("", type("×"))
        assertEquals("2×(3)", type("2(3)"))
        assertEquals("2", type("2)"))
        assertEquals("", type("%"))
    }
}
