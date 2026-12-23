package app.pocketcalc.importing

import org.json.JSONArray
import org.json.JSONObject

/**
 * Reads one conversation from Instagram's "Download your information" (JSON format):
 * `messages/inbox/<conversation>/message_1.json`, `message_2.json`, … each holding part of it.
 */
object InstagramParser {
    /** Instagram's own notices and reactions, not things anyone wrote. */
    private val notices = listOf(
        Regex("""^Liked a message$"""),
        Regex("""^Reacted .+ to (your|their|a) message$"""),
        Regex("""^.+ sent an attachment\.?$"""),
    )

    fun parse(files: List<String>): ParsedChat {
        require(files.isNotEmpty()) { "no Instagram messages" }
        var title = ""
        val messages = ArrayList<ParsedMessage>()
        for (file in files) {
            val json = JSONObject(file)
            title = title.ifEmpty { fixText(json.optString("title")) }
            val items: JSONArray = json.optJSONArray("messages") ?: continue
            for (i in 0 until items.length()) {
                val item = items.getJSONObject(i)
                val sender = fixText(item.optString("sender_name"))
                val sentAt = item.optLong("timestamp_ms", -1)
                if (sender.isEmpty() || sentAt < 0) continue
                val content = if (item.has("content")) fixText(item.getString("content")) else ""
                val hasMedia = listOf("photos", "videos", "audio_files", "gifs", "sticker", "files").any { item.has(it) }
                val shared = item.optJSONObject("share")?.optString("link").orEmpty()
                when {
                    content.isNotEmpty() && notices.none { it.matches(content) } -> messages += ParsedMessage(sentAt, sender, content)
                    hasMedia -> messages += ParsedMessage(sentAt, sender, "", media = true)
                    shared.isNotEmpty() -> messages += ParsedMessage(sentAt, sender, shared)
                }
            }
        }
        require(messages.isNotEmpty()) { "no messages in this conversation" }
        // Files list newest first; a conversation split across files can overlap, so de-duplicate.
        val ordered = messages.distinct().sortedBy { it.sentAt }
        return ParsedChat(ChatSource.INSTAGRAM, title.ifEmpty { "Instagram chat" }, ordered)
    }

    /**
     * Instagram writes UTF-8 text as if each byte were its own Latin-1 character, so "😊" arrives as
     * "ð\u009f\u0098\u008a". Re-reading those bytes as UTF-8 restores the original.
     */
    fun fixText(text: String): String {
        if (text.isEmpty() || text.any { it.code > 0xFF }) return text
        val bytes = text.toByteArray(Charsets.ISO_8859_1)
        val decoded = bytes.toString(Charsets.UTF_8)
        return if ('�' in decoded) text else decoded
    }
}
