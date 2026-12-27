package app.pocketcalc.pet

import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI

/**
 * Downloads the pet's brain into [part], carrying on from what's already there with an HTTP Range request, and
 * following redirects (GitHub answers a release link with one to its file servers) to GitHub's hosts only. Plain
 * Kotlin: how the bytes travel (Tor, in the app) is the [Fetcher]'s business. It never judges the contents:
 * PetModelFile does, with the SHA-256, once the file is whole.
 */
class PetModelDownload(private val part: File, private val size: Long, private val fetcher: Fetcher) {
    /** One GET of [url], from byte [from] on (a Range request when above 0). Throws IOException if it can't connect. */
    fun interface Fetcher {
        fun get(url: String, from: Long): Reply
    }

    /** A server's answer: [status], [headers] (names in lower case), then the body as it streams in. */
    class Reply(val status: Int, val headers: Map<String, String>, val body: InputStream, private val onClose: () -> Unit = {}) : Closeable {
        override fun close() {
            runCatching { body.close() }
            onClose()
        }
    }

    /** The server answered, but without the file, or sent us elsewhere: trying again soon won't help. */
    class Unavailable(val status: Int) : IOException("download unavailable: $status")

    /** The file there isn't the size this app expects: not the brain this version knows. */
    class WrongFile(message: String) : IOException(message)

    /**
     * Fetches the rest of the file. True once [part] holds all [size] bytes; false if [stopped] said stop (what came
     * is kept). Throws IOException when the connection fails or drops: call again to carry on from there.
     */
    fun run(url: String, stopped: () -> Boolean, progress: (Long) -> Unit): Boolean {
        var have = part.length()
        if (have > size) {
            // Can't be the start of this file.
            part.delete()
            have = 0
        }
        if (have == size) return true
        var at = url
        if (!allowed(URI(at))) throw Unavailable(0)
        for (hop in 0..MAX_REDIRECTS) {
            if (stopped()) return false
            val reply = fetcher.get(at, have)
            try {
                when (reply.status) {
                    301, 302, 303, 307, 308 -> {
                        at = next(at, reply.headers["location"]) ?: throw Unavailable(reply.status)
                        continue
                    }
                    // The whole file: the server didn't take the Range (or none was asked), so it starts again.
                    200 -> {
                        reply.headers["content-length"]?.toLongOrNull()?.let { if (it != size) throw WrongFile("$it bytes, not $size") }
                        return save(reply.body, 0, stopped, progress)
                    }
                    206 -> {
                        val range = contentRange(reply.headers["content-range"]) ?: throw IOException("no content-range")
                        if (range.total != null && range.total != size) throw WrongFile("${range.total} bytes, not $size")
                        if (range.first != have) throw IOException("range from ${range.first}, asked $have")
                        return save(reply.body, have, stopped, progress)
                    }
                    // Asked for bytes past its end: the file there is shorter than this one.
                    416 -> throw WrongFile("shorter than $size")
                    in 500..599 -> throw IOException("server error ${reply.status}")
                    else -> throw Unavailable(reply.status)
                }
            } finally {
                reply.close()
            }
        }
        throw Unavailable(0)
    }

    /** Writes [body] into [part] from byte [from] (appended, or the part started afresh at 0). */
    private fun save(body: InputStream, from: Long, stopped: () -> Boolean, progress: (Long) -> Unit): Boolean {
        var have = from
        FileOutputStream(part, from > 0).use { out ->
            val buffer = ByteArray(BUFFER)
            while (true) {
                if (stopped()) return false
                val n = body.read(buffer)
                if (n < 0) break
                if (have + n > size) throw WrongFile("longer than $size")
                out.write(buffer, 0, n)
                have += n
                progress(have)
            }
        }
        if (have < size) throw EOFException("ended at $have of $size")
        return true
    }

    /** "bytes 100-199/1000": the first byte sent, and the whole file's size if the server said. */
    internal class Range(val first: Long, val total: Long?)

    companion object {
        private const val MAX_REDIRECTS = 5
        private const val BUFFER = 64 * 1024

        internal fun contentRange(header: String?): Range? {
            val match = Regex("bytes (\\d+)-(\\d+)/(\\d+|\\*)").matchEntire(header?.trim() ?: return null) ?: return null
            return Range(match.groupValues[1].toLong(), match.groupValues[3].toLongOrNull())
        }

        /** Where a redirect from [from] to [location] leads, or null if it isn't to a host the brain may come from. */
        internal fun next(from: String, location: String?): String? {
            val target = runCatching { URI(from).resolve(URI(location ?: return null)) }.getOrNull() ?: return null
            return if (allowed(target)) target.toString() else null
        }

        /** HTTPS, on the usual port, from GitHub or its file servers. */
        internal fun allowed(uri: URI): Boolean {
            val host = uri.host?.lowercase() ?: return false
            return uri.scheme == "https" && (uri.port == -1 || uri.port == 443) &&
                (host == "github.com" || host.endsWith(".githubusercontent.com"))
        }
    }
}

/** The decisions behind the offer of her brain on her screen, apart from Android so they can be tested. */
object BrainOffer {
    /** What a tap on "Get it" leads to, before a byte moves. */
    enum class Before { GO, ASK_MOBILE_DATA, NO_SPACE }

    /**
     * Shown only where she could use it: on a phone with the RAM to hold her brain (fewer than 6 GB never could),
     * without it yet, and with no whole copy on its way (the complete APK's, or one pushed over adb).
     */
    fun shows(totalRam: Long, hasBrain: Boolean, comesAnotherWay: Boolean): Boolean =
        PetModelHost.canHold(totalRam) && !hasBrain && !comesAnotherWay

    /** Free space it takes, with [have] bytes already here: the rest of the file, and room to spare. */
    fun needed(have: Long, size: Long = PetModelFile.SIZE): Long = (size - have).coerceAtLeast(0) + PetModelFile.SPARE_BYTES

    /** Room first (no use asking about mobile data without it), then mobile data needs a yes. */
    fun before(free: Long, have: Long, metered: Boolean, overMobileData: Boolean, size: Long = PetModelFile.SIZE): Before = when {
        free < needed(have, size) -> Before.NO_SPACE
        metered && !overMobileData -> Before.ASK_MOBILE_DATA
        else -> Before.GO
    }
}
