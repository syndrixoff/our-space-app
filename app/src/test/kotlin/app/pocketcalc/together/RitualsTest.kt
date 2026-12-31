package app.pocketcalc.together

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RitualsTest {
    private val today = LocalDate.of(2026, 12, 31)
    private fun said(text: String, at: Long = 1) = Moment(at, true, text)

    @Test
    fun yearsFirstThenMonths() {
        val days = OnThisDay.days(LocalDate.of(2026, 12, 15), LocalDate.of(2024, 5, 1))
        assertEquals(listOf(LocalDate.of(2025, 12, 15), LocalDate.of(2024, 12, 15), LocalDate.of(2026, 6, 15), LocalDate.of(2026, 11, 15)), days.map { it.second })
        assertTrue(OnThisDay.days(today, today).isEmpty())
    }

    @Test
    fun theDayIsAlwaysTheSameDay() {
        // No 29 February in 2027, and no 31 in November or June.
        assertTrue(OnThisDay.days(LocalDate.of(2028, 2, 29), LocalDate.of(2020, 1, 1)).filter { "year" in it.first }.all { it.second.dayOfMonth == 29 })
        assertTrue(OnThisDay.days(today, LocalDate.of(2026, 1, 1)).isEmpty())
    }

    @Test
    fun aQuarrelNeverComesBack() {
        val day = today.minusYears(1)
        val nice = said("I love our little kitchen so much", 5)
        assertNotNull(OnThisDay.of("A year ago", day, listOf(nice, said("see you at the station at six", 6))))
        val angry = List(3) { said("I'm so angry with you right now", 7L + it) }
        assertNull(OnThisDay.of("A year ago", day, listOf(nice) + angry + Moment(9, false, null, "photo")))
        assertNull(OnThisDay.of("A year ago", day, listOf(said("\uD83C\uDD98 SOS: I need you now."))))
        assertNull(OnThisDay.of("A year ago", day, listOf(said("⚠️ THREAT: someone tried to get into our space"))))
    }

    @Test
    fun shortTalkAndLinksAreNotMemories() {
        val day = today.minusYears(1)
        assertNull(OnThisDay.of("A year ago", day, listOf(said("ok"), said("https://example.com/something/long"), said("😂😂😂😂😂😂😂😂"))))
        val back = OnThisDay.of("A year ago", day, listOf(said("ok"), said("the train leaves at nine", 3), said("I love you more than cake", 9), said("we bought the blue chairs", 2)))!!
        assertEquals(2, back.words.size)
        assertTrue(back.words.any { "love" in it.text!! })
        assertEquals(back.words.sortedBy { it.at }, back.words)
    }

    @Test
    fun theNearestDateAheadCounts() {
        val dates = listOf(
            Triple("Anniversary", LocalDate.of(2023, 1, 10), true), Triple("Ooty", LocalDate.of(2027, 1, 8), false),
            Triple("Past", LocalDate.of(2026, 12, 1), false), Triple("Far", LocalDate.of(2027, 9, 1), false),
        )
        assertEquals("Ooty" to 8L, coming(dates, today)!!.let { it.title to it.days })
        assertEquals("Anniversary" to 10L, coming(dates.filter { it.first != "Ooty" }, today)!!.let { it.title to it.days })
        assertNull(coming(dates.filter { it.first == "Past" || it.first == "Far" }, today))
        assertEquals(0L, coming(listOf(Triple("Now", today, false)), today)!!.days)
        // Born on 29 February: still celebrated in other years.
        assertNotNull(coming(listOf(Triple("Leap", LocalDate.of(2024, 2, 29), true)), LocalDate.of(2027, 2, 1)))
    }

    @Test
    fun mochiHasAnAnswerToEveryQuestion() {
        val all = (0..500).map { DailyQuestion.forDay(today.plusDays(it.toLong())) }.toSet()
        assertTrue("${all.size}", all.size >= 80)
        assertEquals(all.size, all.map { it.second }.toSet().size)
        for ((index, question) in all) {
            assertEquals(question, DailyQuestion.question(index))
            assertTrue(question, DailyQuestion.mochi(index).length in 3..80)
            assertFalse(question, '\\' in DailyQuestion.mochi(index) || '|' in question)
        }
        assertNull(DailyQuestion.question(-1))
        assertNull(DailyQuestion.question(9_999))
    }

    @Test
    fun mochiCountsSleeps() {
        for (days in 0L..60L) assertTrue(MochiRituals.onComing(Coming("x", today.plusDays(days), days)).isNotBlank())
        assertTrue("3 sleeps" in MochiRituals.onComing(Coming("x", today.plusDays(3), 3)))
    }
}
