package app.pocketcalc.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class ArrivalTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val clock = DateTimeFormatter.ofPattern("HH:mm")
    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun onlyWhatReallyCameLate() {
        val sent = at("2026-12-31T14:10")
        assertFalse(Arrival.late(sent, sent + 30_000))
        assertFalse(Arrival.late(sent, sent + Arrival.LATE_MS - 1))
        assertTrue(Arrival.late(sent, sent + Arrival.LATE_MS))
        // Their clock is ahead, or it was stored before arrivals were noted.
        assertFalse(Arrival.late(sent, sent - 600_000))
        assertFalse(Arrival.late(sent, null))
    }

    @Test
    fun saysTheDayOnlyWhenItIsAnother() {
        assertEquals("arrived 15:00", Arrival.note(at("2026-12-31T14:10"), at("2026-12-31T15:00"), zone, clock))
        assertEquals("arrived 1 Jan, 08:05", Arrival.note(at("2026-12-31T23:50"), at("2027-01-01T08:05"), zone, clock))
    }
}
