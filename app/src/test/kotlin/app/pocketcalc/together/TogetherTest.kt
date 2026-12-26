package app.pocketcalc.together

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class TogetherTest {
    private val today = LocalDate.of(2026, 12, 22)

    @Test
    fun sameQuestionOnBothPhonesAndANewOneTomorrow() {
        assertEquals(DailyQuestion.forDay(today), DailyQuestion.forDay(LocalDate.of(2026, 12, 22)))
        assertNotEquals(DailyQuestion.forDay(today).first, DailyQuestion.forDay(today.plusDays(1)).first)
        // Dates before the start still give a valid question.
        DailyQuestion.forDay(LocalDate.of(2020, 1, 1))
    }

    @Test
    fun thisOrThatIsTheSameOnBothPhonesAndChangesDaily() {
        assertEquals(ThisOrThat.forDay(today), ThisOrThat.forDay(LocalDate.of(2026, 12, 22)))
        assertNotEquals(ThisOrThat.forDay(today).first, ThisOrThat.forDay(today.plusDays(1)).first)
    }

    @Test
    fun togetherCounter() {
        assertEquals("1 year 3 months" to 456L, togetherFor(LocalDate.of(2025, 9, 22), today))
        assertEquals("12 days" to 12L, togetherFor(today.minusDays(12), today))
        assertEquals("1 day" to 1L, togetherFor(today.minusDays(1), today))
    }

    @Test
    fun countdowns() {
        assertEquals("Today!", countdown(today, false, today))
        assertEquals("Tomorrow", countdown(today.plusDays(1), false, today))
        assertEquals("54 days to go", countdown(LocalDate.of(2027, 2, 14), false, today))
        // A yearly date rolls on to its next anniversary.
        assertEquals("54 days to go", countdown(LocalDate.of(2023, 2, 14), true, today))
        assertEquals("2 years 3 months ago", countdown(LocalDate.of(2024, 9, 22), false, today))
        assertEquals("5 days ago", countdown(today.minusDays(5), false, today))
    }

    @Test
    fun theFiveMoodsReadTheirOwnEmojiAndTheOldEight() {
        for (mood in DayMood.entries) assertEquals(mood, DayMood.of(mood.emoji))
        val old = mapOf(
            "😊" to DayMood.GOOD, "😍" to DayMood.GREAT, "😌" to DayMood.GOOD, "🥱" to DayMood.OKAY,
            "😔" to DayMood.LOW, "😤" to DayMood.UPSET, "😰" to DayMood.LOW, "🤒" to DayMood.LOW,
        )
        for ((emoji, mood) in old) assertEquals(emoji, mood, DayMood.of(emoji))
        assertEquals(null, DayMood.of("x"))
        assertEquals(null, DayMood.of(null))
    }
}
