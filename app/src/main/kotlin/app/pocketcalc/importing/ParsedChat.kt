package app.pocketcalc.importing

enum class ChatSource(val label: String) {
    WHATSAPP("WhatsApp"),
    INSTAGRAM("Instagram"),
}

/** One message read from an export, with its original send time (epoch millis). */
data class ParsedMessage(val sentAt: Long, val sender: String, val text: String, val media: Boolean = false)

/** A conversation read from an export, oldest message first. */
class ParsedChat(val source: ChatSource, val title: String, val messages: List<ParsedMessage>) {
    /** Everyone who wrote in it, most active first: in a couple's chat, the two of you. */
    val senders: List<String> = messages.groupingBy { it.sender }.eachCount().entries.sortedByDescending { it.value }.map { it.key }

    val firstAt: Long? get() = messages.firstOrNull()?.sentAt
    val lastAt: Long? get() = messages.lastOrNull()?.sentAt
}
