package app.pocketcalc.disguise

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HintsTest {
    @Test
    fun everyLineComesOnceBeforeAnyComesBack() {
        var queue: String? = null
        var last = -1
        val random = Random(7)
        repeat(50) {
            val round = List(6) { Hints.draw(queue, 6, random).also { queue = it.second }.first }
            assertEquals((0..5).toSet(), round.toSet())
            assertNotEquals("the same line twice in a row", last, round.first())
            last = round.last()
        }
    }

    @Test
    fun aSpoiledQueueStartsAgain() {
        for (bad in listOf("", "|", "x,y|z", "9,-1|4", "1,1,1|")) assertTrue(Hints.draw(bad, 3).first in 0..2)
        assertEquals(0, Hints.draw("0|0", 1).first)
    }

    @Test
    fun eachDisguiseHasItsOwnLinesForEachPartOfTheDay() {
        val all = Disguise.entries.flatMap { d -> DayPart.entries.map { Hints.lines(d, it) } }
        assertEquals(9, all.size)
        assertTrue(all.all { it.size >= 5 })
        assertEquals("no line is shared", all.sumOf { it.size }, all.flatten().toSet().size)
        // Nothing a messenger would say.
        assertFalse(all.flatten().any { Regex("message|partner|chat|secret|code|sent you", RegexOption.IGNORE_CASE).containsMatchIn(it) })
    }

    @Test
    fun aCallIsNeverNamed() {
        for (disguise in Disguise.entries) {
            val lines = Hints.ringingLines(disguise) + Hints.during(disguise)
            assertFalse(lines.any { Regex("call|ring|phone|talk|voice|video|partner|answering|hang", RegexOption.IGNORE_CASE).containsMatchIn(it) })
            assertTrue("never the same as a message's", DayPart.entries.none { part -> Hints.lines(disguise, part).any { it in lines } })
        }
    }

    @Test
    fun theDayIsCutInThree() {
        assertEquals(DayPart.MORNING, DayPart.at(5))
        assertEquals(DayPart.AFTERNOON, DayPart.at(12))
        assertEquals(DayPart.EVENING, DayPart.at(17))
        assertEquals(DayPart.EVENING, DayPart.at(2))
    }
}
