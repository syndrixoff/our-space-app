package app.pocketcalc.chat

import java.io.InputStream
import java.net.IDN
import java.net.URI
import org.json.JSONObject

/**
 * What a link leads to: the page's title and a line about it, in words only. The sender's phone asks the website for it,
 * through Tor, and sends it along encrypted; the receiver's phone never contacts the website.
 */
data class LinkPreview(val link: String, val site: String, val title: String, val about: String) {
    fun json(of: String): JSONObject = JSONObject().put("of", of).put("link", link).put("title", title).put("about", about)

    /** A website and a path on it, both safe to put into a request. */
    internal data class Place(val host: String, val path: String)

    /** The first bytes of a page, or where it sends you instead. */
    internal sealed interface Answer {
        class Page(val html: String) : Answer
        class Elsewhere(val to: String) : Answer
    }

    companion object {
        private const val TITLE = 120
        private const val ABOUT = 200
        private const val MAX_LINK = 1_000
        private const val HOPS = 4
        /** A page says its name near the top. */
        private const val MAX_BYTES = 256 * 1024
        private const val MAX_MS = 40_000L
        /** What any browser starts with: nothing about this app. */
        private const val AGENT = "Mozilla/5.0"
        private val LINK = Regex("""https://[^\s<>"]+""", RegexOption.IGNORE_CASE)
        private val HOST = Regex("""([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z][a-z0-9-]{0,61}[a-z0-9]""")
        /** Names that mean something inside a network, or inside Tor. */
        private val INNER = setOf("local", "localhost", "internal", "lan", "home", "onion", "test", "invalid", "example", "arpa")

        /** The first web address in [text], or null. */
        fun linkIn(text: String): String? = LINK.find(text)?.value
            // A full stop or a bracket after a link belongs to the sentence.
            ?.trimEnd('.', ',', ';', ':', '!', '?', '\'', '*', '_', '~')?.let { if (it.endsWith(')') && '(' !in it) it.dropLast(1) else it }
            ?.takeIf { it.length <= MAX_LINK && place(it) != null }

        /** Where [link] points: only https, on the usual port, at a public name; never an address or a password in it. */
        internal fun place(link: String): Place? = runCatching {
            val uri = URI(link)
            if (!uri.scheme.equals("https", ignoreCase = true) || uri.port !in setOf(-1, 443) || uri.rawUserInfo != null) return null
            val host = IDN.toASCII(uri.host ?: return null).lowercase()
            if (host.length > 253 || !HOST.matches(host) || host.substringAfterLast('.') in INNER) return null
            val path = URI(uri.rawPath.orEmpty().ifEmpty { "/" } + (uri.rawQuery?.let { "?$it" } ?: "")).toASCIIString()
            // Nothing that could end the request line early.
            if (path.any { it <= ' ' || it > '~' } || !path.startsWith("/")) null else Place(host, path)
        }.getOrNull()

        /** Asks the website, following it if it sends us on. Null if it can't be had. Takes seconds: off the main thread. */
        fun fetch(link: String, messenger: Messenger): LinkPreview? = follow(link) { place ->
            messenger.page(place.host, place.path, AGENT).use { reply ->
                when (reply.status) {
                    200 -> if (reply.headers["content-type"].orEmpty().contains("html", ignoreCase = true)) {
                        Answer.Page(head(reply.body).toString(encoding(reply.headers["content-type"].orEmpty())))
                    } else null
                    301, 302, 303, 307, 308 -> reply.headers["location"]?.let(Answer::Elsewhere)
                    else -> null
                }
            }
        }

        internal fun follow(link: String, ask: (Place) -> Answer?): LinkPreview? {
            var at = link
            repeat(HOPS) {
                val place = place(at) ?: return null
                when (val answer = runCatching { ask(place) }.getOrNull() ?: return null) {
                    is Answer.Page -> return read(link, answer.html)
                    is Answer.Elsewhere -> at = runCatching { URI(at).resolve(answer.to).toString() }.getOrNull() ?: return null
                }
            }
            return null
        }

        private fun head(body: InputStream): ByteArray {
            val until = System.nanoTime() + MAX_MS * 1_000_000
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            while (out.size() < MAX_BYTES && System.nanoTime() < until) {
                val n = body.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.toString("ISO-8859-1").contains("</head", ignoreCase = true)) break
            }
            return out.toByteArray()
        }

        private fun encoding(type: String): java.nio.charset.Charset = runCatching {
            charset(Regex("""charset=["']?([\w-]+)""", RegexOption.IGNORE_CASE).find(type)!!.groupValues[1])
        }.getOrDefault(Charsets.UTF_8)

        /** The page's name for itself. Null if it has none. */
        internal fun read(link: String, html: String): LinkPreview? {
            val site = place(link)?.host ?: return null
            val meta = META.findAll(html).mapNotNull { tag ->
                val said = ATTRIBUTE.findAll(tag.value).associate { it.groupValues[1].lowercase() to it.groupValues[3].ifEmpty { it.groupValues[4] } }
                val name = said["property"] ?: said["name"] ?: return@mapNotNull null
                said["content"]?.let { name.lowercase() to it }
            }.toList().asReversed().toMap()
            val title = clean(meta["og:title"] ?: PAGE_TITLE.find(html)?.groupValues?.get(1).orEmpty(), TITLE)
            if (title.isEmpty()) return null
            return LinkPreview(link, site.removePrefix("www."), title, clean(meta["og:description"] ?: meta["description"].orEmpty(), ABOUT))
        }

        /** From the partner. The site's name comes from the link itself, never from what the preview claims. */
        fun from(data: JSONObject): LinkPreview? {
            val link = data.optString("link").takeIf { it.length <= MAX_LINK } ?: return null
            val site = place(link)?.host?.removePrefix("www.") ?: return null
            val title = clean(data.optString("title"), TITLE)
            return if (title.isEmpty()) null else LinkPreview(link, site, title, clean(data.optString("about"), ABOUT))
        }

        private val META = Regex("""<meta\b[^>]{0,2000}>""", RegexOption.IGNORE_CASE)
        private val ATTRIBUTE = Regex("""([\w:-]+)\s*=\s*("([^"]*)"|'([^']*)')""")
        private val PAGE_TITLE = Regex("""<title\b[^>]{0,500}>([^<]{0,2000})""", RegexOption.IGNORE_CASE)
        private val ENTITY = Regex("""&(#x?[0-9a-fA-F]{1,6}|[a-z]{2,6});""")
        private val NAMED = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ", "ndash" to "–", "mdash" to "—", "hellip" to "…")

        private fun clean(text: String, most: Int): String {
            val plain = ENTITY.replace(text) { found ->
                val code = found.groupValues[1]
                val number = when {
                    code.startsWith("#x") -> code.drop(2).toIntOrNull(16)
                    code.startsWith("#") -> code.drop(1).toIntOrNull()
                    else -> return@replace NAMED[code] ?: found.value
                }
                number?.takeIf { Character.isValidCodePoint(it) && it !in 0xD800..0xDFFF }?.let { String(Character.toChars(it)) } ?: ""
            }
            // No control characters, and none that turn the direction of the text around to disguise it.
            val seen = plain.filterNot { it.isISOControl() && !it.isWhitespace() || it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069' }
                .replace(Regex("""\s+"""), " ").trim()
            if (seen.length <= most) return seen
            val end = if (seen[most - 1].isHighSurrogate()) most - 1 else most
            return seen.take(end).trimEnd() + "…"
        }
    }
}
