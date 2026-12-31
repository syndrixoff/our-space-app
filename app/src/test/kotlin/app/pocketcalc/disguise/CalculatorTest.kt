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
    fun oneKeyForBothBrackets() {
        fun keys(keys: String) = keys.fold("") { input, key -> if (key == 'b') Calculator.bracket(input) else Calculator.press(input, key) }
        assertEquals("(2+3)", keys("b2+3b"))
        assertEquals("2×(3)", keys("2b3b"))
        assertEquals("((2))", keys("bb2bb"))
        assertEquals("(2+(", keys("b2+b"))
        assertEquals("((2))", Calculator.closed("((2"))
    }

    @Test
    fun longNumbersAreGrouped() {
        assertEquals("1,234,567×89−1,000.12345", Calculator.shown("1234567×89-1000.12345"))
        assertEquals("0.12345", Calculator.shown("0.12345"))
        assertEquals("999", Calculator.shown("999"))
        assertEquals("1E+15", Calculator.shown("1E+15"))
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
