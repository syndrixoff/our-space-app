package app.pocketcalc.pet

import app.pocketcalc.mind.Kit
import app.pocketcalc.mind.Sense
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest
import kotlin.random.Random

class PetModelDownloadTest {
    @get:Rule val folder = TemporaryFolder()

    private val brain = Random(20261226).nextBytes(300_000)
    private val sha = MessageDigest.getInstance("SHA-256").digest(brain).joinToString("") { "%02x".format(it) }

    /** Hugging Face, as far as the download sees it: the file link redirects to a signed file server link, which takes Range. */
    private inner class Hub(private val file: ByteArray = brain) : PetModelDownload.Fetcher {
        val asked = ArrayList<Pair<String, Long>>()
        var ignoresRange = false
        /** The next reply's body breaks after this many bytes, once. */
        var dropAfter: Int? = null
        var status: Int? = null

        override fun get(url: String, from: Long): PetModelDownload.Reply {
            asked += url to from
            status?.let { return PetModelDownload.Reply(it, emptyMap(), ByteArrayInputStream(ByteArray(0))) }
            if (url == URL) return PetModelDownload.Reply(302, mapOf("location" to ASSET), ByteArrayInputStream(ByteArray(0)))
            assertEquals(ASSET, url)
            if (from >= file.size) return PetModelDownload.Reply(416, mapOf("content-range" to "bytes */${file.size}"), ByteArrayInputStream(ByteArray(0)))
            val start = if (ignoresRange) 0 else from.toInt()
            val body: InputStream = ByteArrayInputStream(file, start, file.size - start).let { whole ->
                dropAfter?.let { n -> dropAfter = null; Breaks(whole, n) } ?: whole
            }
            return if (from > 0 && !ignoresRange) {
                PetModelDownload.Reply(206, mapOf("content-range" to "bytes $from-${file.size - 1}/${file.size}", "content-length" to "${file.size - from}"), body)
            } else {
                PetModelDownload.Reply(200, mapOf("content-length" to "${file.size}"), body)
            }
        }
    }

    /** A connection that drops after [after] bytes. */
    private class Breaks(private val input: InputStream, private var after: Int) : InputStream() {
        override fun read(): Int = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (after == 0) throw IOException("connection reset")
            val n = input.read(b, off, minOf(len, after))
            if (n > 0) after -= n
            return n
        }
    }

    private fun part() = File(folder.root, "${PetModelFile.NAME}.part")

    private fun download(server: Hub, size: Long = brain.size.toLong(), stopped: () -> Boolean = { false }): Boolean =
        PetModelDownload(part(), size, server).run(URL, stopped) { }

    @Test
    fun resumesFromAPartialFileWithARangeRequest() {
        part().writeBytes(brain.copyOf(120_000))
        val hub = Hub()
        assertTrue(download(hub))
        // The file link first, then the file server it redirects to, asked only for the rest.
        assertEquals(listOf(URL to 120_000L, ASSET to 120_000L), hub.asked)
        assertArrayEquals(brain, part().readBytes())
    }

    @Test
    fun carriesOnFromWhereADropLeftIt() {
        val hub = Hub().apply { dropAfter = 70_000 }
        try {
            download(hub)
            fail("the drop should end this go")
        } catch (dropped: IOException) {
            // Expected: the service waits a little and calls again.
        }
        assertEquals(70_000L, part().length())
        assertTrue(download(hub))
        assertEquals(70_000L, hub.asked.last().second)
        assertArrayEquals(brain, part().readBytes())
    }

    @Test
    fun startsAgainWhenTheServerIgnoresTheRange() {
        part().writeBytes(brain.copyOf(100_000))
        assertTrue(download(Hub().apply { ignoresRange = true }))
        assertArrayEquals(brain, part().readBytes())
    }

    @Test
    fun aWholePartNeedsNoDownload() {
        part().writeBytes(brain)
        val hub = Hub()
        assertTrue(download(hub))
        assertTrue(hub.asked.isEmpty())
    }

    @Test
    fun stoppingKeepsWhatCame() {
        var reads = 0
        assertFalse(download(Hub(), stopped = { reads++ > 2 }))
        assertTrue(part().length() in 1 until brain.size)
    }

    @Test
    fun aFileOfAnotherSizeIsRefused() {
        // This version knows a 300,000-byte brain; the server has a bigger one (a newer brain, say).
        part().writeBytes(brain.copyOf(1_000))
        assertThrows<PetModelDownload.WrongFile> { download(Hub(brain + ByteArray(10))) }
        assertThrows<PetModelDownload.WrongFile> { download(Hub(brain.copyOf(500))) }
    }

    @Test
    fun missingIsUnavailableButAServerErrorIsRetried() {
        assertThrows<PetModelDownload.Unavailable> { download(Hub().apply { status = 404 }) }
        val error = assertThrows<IOException> { download(Hub().apply { status = 503 }) }
        assertFalse(error is PetModelDownload.Unavailable)
    }

    @Test
    fun redirectsAreFollowedOnlyToHuggingFace() {
        assertEquals(ASSET, PetModelDownload.next(URL, ASSET))
        assertNull(PetModelDownload.next(URL, "https://example.com/pet-brain-q4_k_m.gguf"))
        assertNull(PetModelDownload.next(URL, "http://us.aws.cdn.hf.co/x"))
        assertNull(PetModelDownload.next(URL, "https://huggingface.co.example.com/x"))
        assertNull(PetModelDownload.next(URL, "https://us.aws.cdn.hf.co:8443/x"))
        assertNull(PetModelDownload.next(URL, null))
        // A relative one stays there.
        assertEquals("https://huggingface.co/elsewhere", PetModelDownload.next(URL, "/elsewhere"))
        assertTrue(PetModelDownload.allowed(URI(URL)))
    }

    @Test
    fun readsContentRange() {
        val range = PetModelDownload.contentRange("bytes 120000-299999/300000")
        assertNotNull(range)
        assertEquals(120_000L, range!!.first)
        assertEquals(300_000L, range.total)
        assertNull(PetModelDownload.contentRange("bytes 1-2/*")!!.total)
        assertNull(PetModelDownload.contentRange("items 1-2/3"))
    }

    @Test
    fun theRightFileIsKeptAndADamagedOneDeleted() {
        val file = File(folder.root, PetModelFile.NAME)
        val checked = File(folder.root, "${PetModelFile.NAME}.ok")

        part().writeBytes(brain.copyOf().also { it[150_000] = (it[150_000] + 1).toByte() })
        assertFalse(PetModelFile.adopt(part(), file, checked, sha))
        assertFalse("a damaged download is deleted", part().exists())
        assertFalse(file.exists())
        assertFalse(checked.exists())

        part().writeBytes(brain)
        assertTrue(PetModelFile.adopt(part(), file, checked, sha))
        assertFalse(part().exists())
        assertArrayEquals(brain, file.readBytes())
        assertTrue(checked.readText().startsWith(sha))
    }

    @Test
    fun everyPhoneGetsAllTheModels() {
        assertEquals(listOf(Lfm.SMALL, Sense.VOICE, Sense.HEARING, Sense.SEARCH_ALL), Kit.pieces(36).map { it.file })
        // The speech library needs Android 9.
        assertEquals(listOf(Lfm.SMALL, Sense.SEARCH_ALL), Kit.pieces(26).map { it.file })
        assertEquals(1.6, Kit.pieces(36).sumOf { it.file.size } / 1e9, 0.01)
    }

    @Test
    fun aSmallPhoneLoadsHerOnlyWithRoomToSpare() {
        assertTrue(Lfm.SMALL.fits(1_900_000_000, 950_000_000))
        assertFalse(Lfm.SMALL.fits(1_900_000_000, 700_000_000))
    }

    @Test
    fun everyModelComesFromAFixedVersion() {
        for (piece in Kit.pieces(36)) {
            assertTrue(PetModelDownload.allowed(URI(piece.url)))
            assertTrue(piece.url, Regex(".*/resolve/[0-9a-f]{40}/" + Regex.escape(piece.file.file)).matches(piece.url))
        }
    }

    @Test
    fun notEnoughSpaceFailsBeforeAnythingMoves() {
        val mb = 1024L * 1024
        val size = 940 * mb
        // All of it and 500 MB to spare.
        assertEquals(1_440 * mb, BrainOffer.needed(0, size))
        assertEquals(BrainOffer.Before.NO_SPACE, BrainOffer.before(free = 1_024 * mb, have = 0, metered = false, overMobileData = false, size))
        // Space is looked at first: no question about mobile data without room for it.
        assertEquals(BrainOffer.Before.NO_SPACE, BrainOffer.before(free = 1_024 * mb, have = 0, metered = true, overMobileData = false, size))
        // With 600 MB already here, the rest fits in 1 GB.
        assertEquals(BrainOffer.Before.GO, BrainOffer.before(free = 1_024 * mb, have = 600 * mb, metered = false, overMobileData = false, size))
        assertEquals(BrainOffer.Before.GO, BrainOffer.before(free = 4_096 * mb, have = 0, metered = false, overMobileData = false, size))
    }

    @Test
    fun mobileDataAsksFirstButMayGoAhead() {
        val plenty = 8_192L * 1024 * 1024
        assertEquals(BrainOffer.Before.ASK_MOBILE_DATA, BrainOffer.before(plenty, have = 0, metered = true, overMobileData = false, size = 1_000))
        assertEquals(BrainOffer.Before.GO, BrainOffer.before(plenty, have = 0, metered = true, overMobileData = true, size = 1_000))
    }

    private inline fun <reified T : Throwable> assertThrows(block: () -> Unit): T {
        try {
            block()
        } catch (thrown: Throwable) {
            if (thrown is T) return thrown
            throw AssertionError("expected ${T::class.simpleName}, got $thrown")
        }
        throw AssertionError("expected ${T::class.simpleName}, nothing thrown")
    }

    private companion object {
        const val URL = "https://huggingface.co/litert-community/some-model/resolve/0123456789abcdef0123456789abcdef01234567/model.litertlm"
        /** What such a link redirects to (signature shortened). */
        const val ASSET = "https://us.aws.cdn.hf.co/xet-bridge-us/6abc2a8f/46fc730e?response-content-disposition=inline%3B+filename*%3DUTF-8%27%27model.litertlm%3B&Expires=1798700000&Signature=AbC%2Bd~x_&Key-Pair-Id=K1"
    }
}
