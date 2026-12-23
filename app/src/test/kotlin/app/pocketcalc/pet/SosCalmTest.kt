package app.pocketcalc.pet

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SosCalmTest {
    @After
    fun clear() = SosCalm.clear()

    @Test
    fun anSosKeepsHerCalmForHalfAnHour() {
        SosCalm.raise(PetCue.SOS_RECEIVED, now = 1_000L)
        assertTrue(SosCalm.active(now = 1_000L + 29 * 60_000L))
        assertFalse(SosCalm.active(now = 1_000L + 31 * 60_000L))
        assertEquals(PetCue.SOS_RECEIVED, SosCalm.last)
    }

    @Test
    fun nothingPlayfulWhileCalm() {
        for (anim in listOf(Anim.BOUNCE, Anim.JUMP, Anim.SPIN, Anim.WIGGLE, Anim.DANCE, Anim.HEART_EYES, Anim.BLUSH, Anim.WAVE)) {
            assertFalse("$anim", SosCalm.allows(anim))
        }
        assertTrue(SosCalm.allows(Anim.LOOK_AROUND))
    }
}
