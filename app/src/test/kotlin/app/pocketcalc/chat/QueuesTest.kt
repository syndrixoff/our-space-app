package app.pocketcalc.chat

import app.pocketcalc.together.MagicQueue
import app.pocketcalc.together.WordMagic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueuesTest {
    private fun OutboxOrder.of(vararg ids: String) = line(ids.toList(), { it }) { it == "sos" }

    @Test
    fun firstInFirstOutWithOnlyAnSosAhead() {
        assertEquals(listOf("c", "a", "b"), OutboxOrder().of("c", "a", "b"))
        assertEquals(listOf("sos", "a", "b", "c"), OutboxOrder().of("a", "b", "sos", "c"))
    }

    @Test
    fun oneTheyRefuseNeverHoldsUpTheRest() {
        val order = OutboxOrder()
        order.refused("a")
        assertEquals(listOf("b", "c", "a"), order.of("a", "b", "c"))
        // Refused more often: further back. Still there, so it's tried again.
        order.refused("b")
        order.refused("b")
        assertEquals(listOf("c", "a", "b"), order.of("a", "b", "c"))
    }

    @Test
    fun anSosStaysFirstEvenIfRefusedOnce() {
        val order = OutboxOrder()
        order.refused("sos")
        assertEquals(listOf("sos", "a"), order.of("a", "sos"))
    }

    @Test
    fun momentsTakeTurnsAndNoneIsCutOff() {
        val queue = MagicQueue()
        assertTrue(queue.add(WordMagic.LOVE))
        assertFalse(queue.add(WordMagic.HUG))
        assertFalse(queue.add(WordMagic.NIGHT))
        assertEquals(WordMagic.LOVE, queue.playing)
        assertEquals(WordMagic.HUG, queue.next())
        assertEquals(WordMagic.NIGHT, queue.next())
        assertNull(queue.next())
        assertTrue(queue.add(WordMagic.LOVE))
    }

    @Test
    fun aBurstDoesntBecomeAMinuteOfFireworks() {
        val queue = MagicQueue()
        repeat(5) { queue.add(WordMagic.LAUGH) }
        assertNull(queue.next())
        repeat(20) { queue.add(if (it % 2 == 0) WordMagic.LOVE else WordMagic.HUG) }
        assertEquals(1 + MagicQueue.MOST, generateSequence(queue.playing) { queue.next() }.count())
    }
}
