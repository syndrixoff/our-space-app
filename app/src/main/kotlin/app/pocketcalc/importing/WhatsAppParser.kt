package app.pocketcalc.importing

import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Reads WhatsApp's "Export chat" text. Formats differ by phone and region:
 *
 *   Android: `22/12/26, 9:15 pm - Priya: see you soon`
 *   iPhone:  `[22/12/2026, 21:15:03] Priya: see you soon`
 *
 * Day/month order isn't marked anywhere, so it's worked out from the whole file: a first number
 * above 12 means day-first, a second number above 12 means month-first, and if nothing decides it,
 * day-first (the Indian default). Lines without a date continue the previous message.
 */
object WhatsAppParser {
    private val android = Regex("""^(\d{1,2})[/.\-](\d{1,2})[/.\-](\d{2,4}),?\s+(\d{1,2})[:.](\d{2})(?:[:.](\d{2}))?\s*([aApP]\.?\s?[mM]\.?)?\s+-\s(.*)$""")
    private val iphone = Regex("""^\[(\d{1,2})[/.\-](\d{1,2})[/.\-](\d{2,4}),?\s+(\d{1,2})[:.](\d{2})(?:[:.](\d{2}))?\s*([aApP]\.?\s?[mM]\.?)?]\s(.*)$""")
    private val mediaPlaceholders = listOf(
        Regex("""^<Media omitted>$""", RegexOption.IGNORE_CASE),
        Regex("""^(image|video|audio|sticker|GIF|document|Contact card) omitted$""", RegexOption.IGNORE_CASE),
        Regex("""^<attached: .+>$"""),
        Regex("""^.+ \(file attached\)$"""),
    )
    private const val EDITED = "<This message was edited>"

    private class Entry(val first: Int, val second: Int, val year: Int, val hour: Int, val minute: Int, val second2: Int, val meridiem: String?, val rest: StringBuilder)

    fun parse(text: String, zone: ZoneId = ZoneId.systemDefault()): ParsedChat {
        val entries = ArrayList<Entry>()
        for (raw in text.lineSequence()) {
            val line = clean(raw)
            val match = android.matchEntire(line) ?: iphone.matchEntire(line)
            if (match == null) {
                // A line break inside the previous message.
                entries.lastOrNull()?.rest?.append('\n')?.append(line)
                continue
            }
            val g = match.groupValues
            entries += Entry(
                first = g[1].toInt(), second = g[2].toInt(), year = g[3].toInt(),
                hour = g[4].toInt(), minute = g[5].toInt(), second2 = g[6].toIntOrNull() ?: 0,
                meridiem = g[7].ifEmpty { null }, rest = StringBuilder(g[8]),
            )
        }
        require(entries.isNotEmpty()) { "not a WhatsApp chat export" }

        val dayFirst = when {
            entries.any { it.first > 12 } -> true
            entries.any { it.second > 12 } -> false
            else -> true
        }
        val messages = entries.mapNotNull { entry ->
            // "Name: text". Lines without it are WhatsApp's own notices (encryption, group changes).
            val rest = entry.rest.toString()
            val split = rest.indexOf(": ")
            if (split <= 0 || split > 80) return@mapNotNull null
            val sender = rest.substring(0, split).trim()
            var body = rest.substring(split + 2).removeSuffix(EDITED).trimEnd()
            val media = mediaPlaceholders.any { it.matches(body) }
            if (media) body = ""
            // A date that can't be (the 31st of February) costs that one message, not the whole chat.
            val sentAt = try { timestamp(entry, dayFirst, zone) } catch (impossible: DateTimeException) { return@mapNotNull null }
            ParsedMessage(sentAt, sender, body, media)
        }
        require(messages.isNotEmpty()) { "no messages in this export" }
        return ParsedChat(ChatSource.WHATSAPP, "WhatsApp chat", messages.sortedBy { it.sentAt })
    }

    private fun timestamp(entry: Entry, dayFirst: Boolean, zone: ZoneId): Long {
        val day = if (dayFirst) entry.first else entry.second
        val month = if (dayFirst) entry.second else entry.first
        val year = if (entry.year < 100) 2000 + entry.year else entry.year
        var hour = entry.hour
        val meridiem = entry.meridiem?.lowercase()?.filter { it == 'a' || it == 'p' }
        if (meridiem == "p" && hour < 12) hour += 12
        if (meridiem == "a" && hour == 12) hour = 0
        return LocalDateTime.of(year, month, day, hour, entry.minute, entry.second2).atZone(zone).toInstant().toEpochMilli()
    }

    /** Drops the invisible direction marks WhatsApp adds and normalises its narrow no-break spaces. */
    private fun clean(line: String): String = line
        .replace(Regex("[‎‏‪-‮﻿]"), "")
        .replace(' ', ' ')
        .replace(' ', ' ')
}
