package app.pocketcalc.pet

/**
 * Reading a reply while the model is still writing it. The grammar makes every reply start with {"say":" and
 * keeps quotes and backslashes out of the words, so the words so far are simply everything up to the next quote.
 * No Android here.
 */
object PetText {
    private const val SAY = "{\"say\":\""
    private val SENTENCE_END = Regex("[.!?]+(?=\\s)")

    /** [utf8] as text, leaving out a character that's only partly written yet (an emoji arrives in pieces). */
    fun complete(utf8: ByteArray): String {
        var end = utf8.size
        // Walk back over continuation bytes to the start of the last character; drop it if it isn't whole.
        var i = end - 1
        while (i >= 0 && (utf8[i].toInt() and 0xC0) == 0x80) i--
        if (i >= 0) {
            val lead = utf8[i].toInt() and 0xFF
            val need = when {
                lead < 0x80 -> 1
                lead >= 0xF0 -> 4
                lead >= 0xE0 -> 3
                lead >= 0xC0 -> 2
                else -> 1
            }
            if (end - i < need) end = i
        }
        return String(utf8, 0, end, Charsets.UTF_8)
    }

    /** The words so far, and whether they're finished (the closing quote has come). Null before the words start. */
    fun say(raw: String): Pair<String, Boolean>? {
        if (!raw.startsWith(SAY)) return null
        val close = raw.indexOf('"', SAY.length)
        return if (close < 0) raw.substring(SAY.length) to false else raw.substring(SAY.length, close) to true
    }

    /**
     * The part of [words] that's ready to be shown: whole sentences only, so a line is never cut mid-thought. Once
     * the words are [finished], all of them.
     */
    fun ready(words: String, finished: Boolean): String {
        if (finished) return words.trim()
        val last = SENTENCE_END.findAll(words).lastOrNull() ?: return ""
        return words.substring(0, last.range.last + 1).trim()
    }
}
