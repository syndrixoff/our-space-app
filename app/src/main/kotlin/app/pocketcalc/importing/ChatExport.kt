package app.pocketcalc.importing

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.time.ZoneId
import java.util.zip.ZipInputStream

/**
 * Works out what kind of export was picked and reads every conversation in it:
 * a WhatsApp `.txt` (or the `.zip` WhatsApp makes when sharing), an Instagram
 * "Download your information" `.zip`, or a single Instagram `message_1.json`.
 */
object ChatExport {
    // Text and JSON only; media inside the zip is skipped, so a large download stays cheap to read.
    private const val MAX_ENTRY_BYTES = 64L * 1024 * 1024
    /** All of it together: a small zip can unpack to far more than a phone can hold. */
    private const val MAX_TOTAL_BYTES = 128L * 1024 * 1024
    private val instagramFile = Regex("""(?:^|.*/)messages/(?:inbox|archived_threads)/([^/]+)/message_\d+\.json$""")

    fun read(input: InputStream, zone: ZoneId = ZoneId.systemDefault()): List<ParsedChat> {
        val stream = BufferedInputStream(input)
        stream.mark(4)
        val head = ByteArray(4).also { stream.read(it) }
        stream.reset()
        val isZip = head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()
        if (!isZip) {
            val text = readLimited(stream).toString(Charsets.UTF_8)
            return if (text.trimStart().startsWith("{")) listOf(InstagramParser.parse(listOf(text))) else listOf(WhatsAppParser.parse(text, zone))
        }

        val whatsapp = ArrayList<String>()
        val instagram = LinkedHashMap<String, MutableList<String>>()
        var total = 0L
        fun text(zip: InputStream): String {
            val bytes = readLimited(zip, minOf(MAX_ENTRY_BYTES, MAX_TOTAL_BYTES - total))
            total += bytes.size
            return bytes.toString(Charsets.UTF_8)
        }
        ZipInputStream(stream).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                val name = entry.name.replace('\\', '/')
                val thread = instagramFile.find(name)?.groupValues?.get(1)
                when {
                    thread != null -> instagram.getOrPut(thread) { ArrayList() } += text(zip)
                    name.endsWith(".txt", ignoreCase = true) -> whatsapp += text(zip)
                }
            }
        }
        if (instagram.isNotEmpty()) {
            // Most messages first: in a couple's export the partner's conversation is usually the biggest.
            return instagram.values.mapNotNull { runCatching { InstagramParser.parse(it) }.getOrNull() }.sortedByDescending { it.messages.size }
        }
        val chats = whatsapp.mapNotNull { runCatching { WhatsAppParser.parse(it, zone) }.getOrNull() }
        require(chats.isNotEmpty()) { "no chat found in this file" }
        return chats
    }

    private fun readLimited(input: InputStream, most: Long = MAX_ENTRY_BYTES): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            require(total <= most) { "file too large" }
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }
}
