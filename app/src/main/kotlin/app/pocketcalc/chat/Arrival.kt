package app.pocketcalc.chat

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * When a message from your partner came long after it was sent. It sits in the chat where it was sent, which can be above
 * newer ones, so it says when it came.
 */
object Arrival {
    /** Tor can take a while by itself, and two phones' clocks are never quite the same. */
    const val LATE_MS = 5 * 60_000L

    fun late(sentAt: Long, receivedAt: Long?): Boolean = receivedAt != null && receivedAt - sentAt >= LATE_MS

    /** "arrived 3:00 PM", with the day if it came on another one. */
    fun note(sentAt: Long, receivedAt: Long, zone: ZoneId, time: DateTimeFormatter): String {
        val sent = Instant.ofEpochMilli(sentAt).atZone(zone)
        val came = Instant.ofEpochMilli(receivedAt).atZone(zone)
        val day = if (sent.toLocalDate() == came.toLocalDate()) "" else came.format(DateTimeFormatter.ofPattern("d MMM, ", Locale.ENGLISH))
        return "arrived $day${came.format(time)}"
    }
}
