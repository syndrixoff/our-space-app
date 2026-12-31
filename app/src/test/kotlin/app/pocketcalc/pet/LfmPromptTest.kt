package app.pocketcalc.pet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LfmPromptTest {
    private val grammar = "root ::= x\nmood ::= \"happy\" | \"calm\"\nanim ::= \"wave\""

    private fun prompt(type: String, by: String, you: String? = "Sunny", partner: String? = "Kiwi", energy: Int = 80) = PetBrain.prompt(
        "sys",
        PetBrain.input("Mochi", "bunny", "kid", 30, 70, energy, 60, "morning", 7, "both", you, partner, type, by, emptyList(), null),
    )

    @Test
    fun everyEventBecomesPlainEnglish() {
        for (type in PetBrain.EVENTS - PetBrain.SOS) for (by in listOf("you", "partner", "none")) {
            val e = LfmPrompt.event(prompt(type, by))!!
            val text = LfmPrompt.user(e)
            assertFalse(type, "_" in text || "{" in text)
            assertTrue(LfmPrompt.system(e).contains("Mochi"))
        }
        assertTrue(LfmPrompt.user(LfmPrompt.event(prompt("fed", "partner"))!!).startsWith("Kiwi fed Mochi."))
        assertTrue(LfmPrompt.user(LfmPrompt.event(prompt("fed", "partner", null, null))!!).startsWith("Your partner fed Mochi."))
        assertNull(LfmPrompt.event("no turns here"))
    }

    @Test
    fun examplesNeverGiveAwayTheAnswer() {
        for (type in PetBrain.EVENTS - PetBrain.SOS) for (seed in 1..20) {
            val e = LfmPrompt.event(prompt(type, "partner"))!!
            val shots = LfmPrompt.examples(e, seed)
            assertEquals(5, shots.size)
            assertFalse(type, shots.any { it.first == LfmPrompt.user(e) })
            assertFalse(shots.any { "{" in it.first + it.second })
            for ((_, says) in shots) assertEquals(says to true, LfmPrompt.tidy(says, true, "Mochi"))
        }
    }

    @Test
    fun wordsAreMadePlain() {
        assertEquals("It's so warm, thank you!" to true, LfmPrompt.tidy("Mochi: \u201CIt\u2019s so warm\u2014 thank you! \uD83D\uDC95\u201D", true, "Mochi"))
        assertEquals("Yay!" to true, LfmPrompt.tidy("*wiggles* Yay!\nMore text", false, "Mochi"))
        assertEquals("One. Two!" to true, LfmPrompt.tidy("One. Two! Three", false, "Mochi"))
        assertEquals("Hello th" to false, LfmPrompt.tidy("Hello th", false, "Mochi"))
        assertEquals("Hi Zo\u00eb!" to true, LfmPrompt.tidy("Hi Zo\u00eb!", true, "Mochi"))
        assertEquals("Short." to true, LfmPrompt.tidy("Short. " + "long ".repeat(30), false, "Mochi"))
    }

    @Test
    fun theReplyPassesTheSameReader() {
        val shape = LfmPrompt.Shape(grammar, 1, "Mochi")
        val (part, partDone) = shape.wrap("Yum, that was", false)
        assertFalse(partDone)
        assertEquals("Yum, that was" to false, PetText.say(part))
        val (whole, done) = shape.wrap("Yum, \"that\" was tasty!", true)
        assertTrue(done)
        val reply = PetBrain.parse(whole)
        assertNotNull(reply)
        assertEquals("Yum, that was tasty!", reply!!.say)
        assertEquals("wave", reply.anim)
    }

    @Test
    fun bigModelOnlyOnBigPhones() {
        assertTrue(Lfm.OMNI.fits(11_400_000_000, 4_400_000_000))
        assertFalse(Lfm.OMNI.fits(11_400_000_000, 2_000_000_000))
        assertFalse(Lfm.OMNI.fits(7_500_000_000, 5_000_000_000))
        assertTrue(Lfm.BIG.fits(7_400_000_000, 3_500_000_000))
        assertFalse(Lfm.BIG.fits(7_400_000_000, 2_000_000_000))
        assertFalse(Lfm.BIG.fits(5_600_000_000, 4_000_000_000))
        assertTrue(Lfm.SMALL.fits(3_700_000_000, 1_200_000_000))
    }
}
