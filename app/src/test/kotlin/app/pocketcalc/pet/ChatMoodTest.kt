package app.pocketcalc.pet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatMoodTest {
    private val now = 1_766_000_000_000L
    private fun me(text: String, minutesAgo: Int = 5) = Felt.of(true, now - minutesAgo * 60_000L, text)
    private fun them(text: String, minutesAgo: Int = 5) = Felt.of(false, now - minutesAgo * 60_000L, text)

    @Test
    fun upsetWordsOnBothSidesMakeItTense() {
        val chat = listOf(me("I'm so angry right now"), them("I'm angry too"), me("so annoyed"), them("ok"))
        assertEquals("tense", ChatMood.of(chat, now))
    }

    @Test
    fun oneSideUpsetIsNotAFight() {
        val chat = listOf(me("angry angry"), me("so annoying"), them("ok"), them("hmm"), me("ugh angry"))
        assertEquals(null, ChatMood.of(chat, now).takeIf { it == "tense" })
    }

    @Test
    fun sweetWordsAreLovingAndHappyOnesCheerful() {
        assertEquals("loving", ChatMood.of(listOf(me("love you"), them("miss you"), me("hugs"), them("ok")), now))
        assertEquals("cheerful", ChatMood.of(listOf(me("haha"), them("lol"), me("awesome"), them("ok")), now))
    }

    @Test
    fun tooLittleOrTooLongAgoSaysNothing() {
        assertNull(ChatMood.of(listOf(me("angry"), them("angry")), now))
        val old = listOf(me("angry", 90), them("angry", 90), me("annoying", 90), them("angry", 90))
        assertNull(ChatMood.of(old, now))
    }

    @Test
    fun sheSpeaksUpOnceWhenItTurnsTenseAndAgainWhenItsSweet() {
        val watch = ChatWatch()
        assertEquals(PetCue.CHAT_TENSE, watch.next("tense", now))
        // Still tense: no nagging.
        assertNull(watch.next("tense", now + 60_000))
        assertNull(watch.next(null, now + 120_000))
        assertEquals(PetCue.MADE_UP, watch.next("loving", now + 30 * 60_000L))
        // Sweet without a fight before it is just a sweet chat.
        assertNull(watch.next("cheerful", now + 40 * 60_000L))
    }

    @Test
    fun aQuickSecondFightWaitsItsTurn() {
        val watch = ChatWatch(quietMs = 20 * 60_000L)
        assertEquals(PetCue.CHAT_TENSE, watch.next("tense", now))
        assertNull(watch.next(null, now + 60_000))
        assertNull(watch.next("tense", now + 5 * 60_000L))
        assertNull(watch.next(null, now + 21 * 60_000L))
        assertEquals(PetCue.CHAT_TENSE, watch.next("tense", now + 26 * 60_000L))
    }

    @Test
    fun madeUpOnlyCountsSoonAfterATenseChat() {
        val watch = ChatWatch(madeUpWithinMs = 3 * 60 * 60_000L)
        watch.next("tense", now)
        assertNull(watch.next("loving", now + 4 * 60 * 60_000L))
    }
}
