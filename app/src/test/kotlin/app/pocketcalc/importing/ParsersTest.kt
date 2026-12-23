package app.pocketcalc.importing

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ParsersTest {
    private val india = ZoneId.of("Asia/Kolkata")
    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int = 0) = LocalDateTime.of(y, mo, d, h, mi, s).atZone(india).toInstant().toEpochMilli()

    @Test
    fun whatsappAndroidExportKeepsOriginalTimes() {
        // Indian Android export: day-first, 12-hour with WhatsApp's narrow no-break space before am/pm.
        val export = """
            22/12/26, 9:15${' '}pm - Messages and calls are end-to-end encrypted. No one outside of this chat, not even WhatsApp, can read or listen to them. Tap to learn more.
            22/12/26, 9:15${' '}pm - Priya: hi da 😊
            22/12/26, 9:16${' '}pm - Arun: hey!
            how are you?
            22/12/26, 9:17${' '}pm - Priya: <Media omitted>
            13/01/27, 12:05${' '}am - Arun: happy new month <This message was edited>
        """.trimIndent()
        val chat = WhatsAppParser.parse(export, india)
        assertEquals(4, chat.messages.size) // the encryption notice is skipped
        assertEquals(ParsedMessage(at(2026, 12, 22, 21, 15), "Priya", "hi da 😊"), chat.messages[0])
        assertEquals("hey!\nhow are you?", chat.messages[1].text)
        assertTrue(chat.messages[2].media)
        assertEquals(ParsedMessage(at(2027, 1, 13, 0, 5), "Arun", "happy new month"), chat.messages[3])
        assertEquals(setOf("Priya", "Arun"), chat.senders.toSet())
    }

    @Test
    fun whatsappIphoneExportIsMonthFirstWhenTheDateSaysSo() {
        val export = "‎[12/22/26, 9:15:03 PM] Priya: hi\n" +
            "[12/22/26, 9:16:10 PM] Arun: ‎image omitted\n" +
            "[12/23/26, 7:00:00 AM] Arun: good morning\n"
        val chat = WhatsAppParser.parse(export, india)
        assertEquals(3, chat.messages.size)
        assertEquals(at(2026, 12, 22, 21, 15, 3), chat.messages[0].sentAt)
        assertTrue(chat.messages[1].media)
        assertEquals(at(2026, 12, 23, 7, 0), chat.messages[2].sentAt)
    }

    @Test
    fun whatsapp24HourAndAmbiguousDatesDefaultToDayFirst() {
        val chat = WhatsAppParser.parse("05/06/2026, 21:40 - Priya: hi\n05/06/2026, 21:41 - Arun: hello", india)
        assertEquals(at(2026, 6, 5, 21, 40), chat.messages[0].sentAt)
    }

    @Test
    fun whatsappRejectsFilesThatAreNotExports() {
        assertThrows(IllegalArgumentException::class.java) { WhatsAppParser.parse("just some notes\nnothing here", india) }
    }

    private fun instagramJson(title: String, vararg messages: String) =
        """{"participants":[{"name":"Priya"},{"name":"Arun"}],"title":"$title","messages":[${messages.joinToString(",")}]}"""

    @Test
    fun instagramFixesEmojiEncodingAndSkipsNotices() {
        // Instagram escapes each UTF-8 byte separately: 😊 arrives as four Latin-1 characters.
        val json = instagramJson(
            "Priya",
            """{"sender_name":"Priya","timestamp_ms":1766418000000,"content":"hi da ð\u009f\u0098\u008a"}""",
            """{"sender_name":"Arun","timestamp_ms":1766418060000,"content":"Liked a message"}""",
            """{"sender_name":"Arun","timestamp_ms":1766418120000,"photos":[{"uri":"x.jpg"}]}""",
            """{"sender_name":"Priya","timestamp_ms":1766417940000,"share":{"link":"https://example.com/song"}}""",
        )
        val chat = InstagramParser.parse(listOf(json))
        assertEquals("Priya", chat.title)
        assertEquals(3, chat.messages.size)
        // Sorted oldest first regardless of file order.
        assertEquals("https://example.com/song", chat.messages[0].text)
        assertEquals(ParsedMessage(1766418000000, "Priya", "hi da 😊"), chat.messages[1])
        assertTrue(chat.messages[2].media)
    }

    @Test
    fun instagramMergesSplitFilesWithoutDuplicates() {
        val a = instagramJson("Priya", """{"sender_name":"Priya","timestamp_ms":2000,"content":"two"}""", """{"sender_name":"Arun","timestamp_ms":1000,"content":"one"}""")
        val b = instagramJson("Priya", """{"sender_name":"Arun","timestamp_ms":1000,"content":"one"}""", """{"sender_name":"Arun","timestamp_ms":500,"content":"zero"}""")
        assertEquals(listOf("zero", "one", "two"), InstagramParser.parse(listOf(a, b)).messages.map { it.text })
    }

    @Test
    fun fixTextLeavesProperTextAlone() {
        assertEquals("வணக்கம் 😊", InstagramParser.fixText("வணக்கம் 😊"))
        assertEquals("café", InstagramParser.fixText("café"))
    }

    private fun zip(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, body) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(body.toByteArray())
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Test
    fun exportReaderRecognisesEachKindOfFile() {
        val text = "22/12/26, 9:15 pm - Priya: hi\n22/12/26, 9:16 pm - Arun: hey"
        assertEquals(ChatSource.WHATSAPP, ChatExport.read(ByteArrayInputStream(text.toByteArray()), india).single().source)

        val whatsappZip = zip("WhatsApp Chat with Priya.txt" to text, "IMG-001.jpg" to "binary")
        assertEquals(2, ChatExport.read(ByteArrayInputStream(whatsappZip), india).single().messages.size)

        val json = instagramJson("Priya", """{"sender_name":"Priya","timestamp_ms":1000,"content":"hi"}""")
        assertEquals(ChatSource.INSTAGRAM, ChatExport.read(ByteArrayInputStream(json.toByteArray()), india).single().source)
    }

    @Test
    fun instagramDownloadListsConversationsBiggestFirst() {
        val small = instagramJson("Friend", """{"sender_name":"Friend","timestamp_ms":1000,"content":"yo"}""")
        val big = instagramJson(
            "Priya",
            """{"sender_name":"Priya","timestamp_ms":1000,"content":"hi"}""",
            """{"sender_name":"Arun","timestamp_ms":2000,"content":"hey"}""",
        )
        val download = zip(
            "your_instagram_activity/messages/inbox/friend_1/message_1.json" to small,
            "your_instagram_activity/messages/inbox/priya_2/message_1.json" to big,
            "your_instagram_activity/messages/inbox/priya_2/photos/1.jpg" to "binary",
            "personal_information/profile.json" to "{}",
        )
        val chats = ChatExport.read(ByteArrayInputStream(download), india)
        assertEquals(listOf("Priya", "Friend"), chats.map { it.title })
        assertFalse(chats.any { it.source != ChatSource.INSTAGRAM })
    }
}
