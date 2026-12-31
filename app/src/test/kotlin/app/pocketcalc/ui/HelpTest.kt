package app.pocketcalc.ui

import app.pocketcalc.disguise.Disguise
import app.pocketcalc.disguise.SecretCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HelpTest {
    @Test
    fun everyDisguiseHasItsOwnWayBackIn() {
        for (disguise in Disguise.entries) {
            val all = help(disguise, false).flatMap { it.second }
            assertEquals("no question twice", all.size, all.map { it.question }.toSet().size)
            assertTrue(all.first().text, all.first().text.startsWith("This app opens as"))
            assertFalse(all.any { SecretCode.START in it.text })
        }
        assertEquals(Disguise.entries.size, Disguise.entries.map { help(it, false).first().second.first().text }.toSet().size)
    }
}
