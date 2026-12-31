package app.pocketcalc.ui

import app.pocketcalc.disguise.Disguise
import app.pocketcalc.disguise.SecretCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LessonsTest {
    @Test
    fun eachDisguiseSaysHowToGetBackIn() {
        assertEquals(Disguise.entries.size, Disguise.entries.map { lessons(it, false).first().text }.toSet().size)
        assertTrue(lessons(Disguise.CALCULATOR, false).first().text.contains("press ="))
    }

    @Test
    fun theFingerprintIsMentionedOnlyIfItIsOn() {
        fun said(finger: Boolean) = lessons(Disguise.CALCULATOR, finger).joinToString { it.text + it.more }
        assertTrue("fingerprint" in said(true))
        assertFalse("fingerprint" in said(false))
        assertFalse(SecretCode.START in said(true))
    }

    @Test
    fun someoneWhoMovedIsNotToldToPair() {
        assertTrue(lessons(Disguise.CALCULATOR, false).any { "partner sets up" in it.text })
        assertTrue(lessons(Disguise.CALCULATOR, false, moved = true).none { "Pair" in it.text })
    }
}
