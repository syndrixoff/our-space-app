package app.pocketcalc.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModeTest {
    @Test
    fun systemFollowsThePhoneAndTheOthersDoNot() {
        for (phone in listOf(true, false)) {
            assertEquals(phone, isDark(Mode.SYSTEM, byTime = false, phoneDark = phone, evening = !phone))
            assertFalse(isDark(Mode.LIGHT, byTime = false, phoneDark = phone, evening = true))
            assertTrue(isDark(Mode.DARK, byTime = false, phoneDark = phone, evening = false))
        }
    }

    @Test
    fun byTimeOfDayTheClockDecidesAlone() {
        for (mode in Mode.entries) for (phone in listOf(true, false)) for (evening in listOf(true, false)) {
            assertEquals(evening, isDark(mode, byTime = true, phoneDark = phone, evening = evening))
        }
    }

    @Test
    fun everyLightLookHasADarkPair() {
        for (look in LookBook.light) assertFalse(look.name, LookBook.of(look.afterDark).light)
    }
}
