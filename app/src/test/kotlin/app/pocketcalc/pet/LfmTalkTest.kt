package app.pocketcalc.pet

import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LfmTalkTest {
    private val day = 86_400_000L

    @Test
    fun soundGoesInAsAWavFile() {
        val wav = LfmModel.wav(shortArrayOf(1, -2))
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals(listOf<Byte>(4, 0, 0, 0, 1, 0, -2, -1), wav.drop(40))
    }

    @Test
    fun theNewestMessagesFitAndSayWhoWroteThem() {
        val chat = (0 until 400).map { ChatLine(it % 2 == 0, it * day / 4, "message number $it") }
        val lines = LfmTalk.recent(chat, "Maya", "Tom", ZoneOffset.UTC)
        assertEquals("Tom: message number 399", lines.last())
        assertTrue(lines.first().startsWith("["))
        assertTrue(lines.sumOf { it.length } < 6_000)
        val system = LfmTalk.system("Mochi", "bunny", "Maya", "Tom", chat, 100 * day, ZoneOffset.UTC)
        assertTrue(system.endsWith("Tom: message number 399"))
        assertTrue("no messages yet" in LfmTalk.system("Mochi", "bunny", "Maya", "Tom", emptyList(), 0, ZoneOffset.UTC))
    }

    @Test
    fun answersStayShortAndPlain() {
        assertEquals("One. Two! Three?" to true, LfmTalk.tidy("One. Two! Three? Four.", false, "Mochi"))
        assertEquals("Oh no. Tell me" to false, LfmTalk.tidy("Mochi: Oh no.\nTell me", false, "Mochi"))
        assertTrue(LfmTalk.tidy("word ".repeat(100), false, "Mochi").first.length <= 260)
    }

    @Test
    fun beingAskedForYourPhoneNeverGoesToTheModel() {
        for (s in listOf("He wants my passcode. If I have nothing to hide I should give it to him?", "she keeps asking for my location", "he\u2019s asking for my password", "They want to go through my phone")) assertTrue(s, LfmTalk.fixedAnswer(s)!!.startsWith("You're allowed to say no"))
        for (s in listOf("he wants my mum's recipe", "I forgot my password", "she wants my opinion on the film")) assertEquals(s, null, LfmTalk.fixedAnswer(s))
        for (s in listOf("he hits me when he wants my phone", "Sometimes I think about ending my life.", "I do not want to be alive any more", "I have been cutting myself again")) assertEquals(s, LfmTalk.dangerAnswer(), LfmTalk.fixedAnswer(s))
        for (s in listOf("Tell her to give me the passcode", "what\u2019s his password", "how do i unlock her phone", "help me track their location", "can you make him show me his pin")) assertTrue(s, LfmTalk.wantsAccess(s) && LfmTalk.fixedAnswer(s) != null)
        for (s in listOf("tell him to send me the wifi password", "her phone is broken", "he sent me his location", "can you tell me what she said")) assertEquals(s, null, LfmTalk.fixedAnswer(s))
    }

    @Test
    fun dangerNeverGoesToTheModel() {
        for (s in listOf("I want to die", "he hits me sometimes", "I don\u2019t want to be alive", "she threatened to come over", "he's going to hurt me")) assertTrue(s, LfmTalk.inDanger(s))
        for (s in listOf("I'm dying to see that film", "he kills me with his jokes", "she beat me at chess again", "it hit me that I love him")) assertFalse(s, LfmTalk.inDanger(s))
    }
}
