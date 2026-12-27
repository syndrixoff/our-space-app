package app.pocketcalc.pet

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

    /** GitHub, as far as the download sees it: the release link redirects to a signed file server link, which takes Range. */
    private inner class GitHub(private val file: ByteArray = brain) : PetModelDownload.Fetcher {
        val asked = ArrayList<Pair<String, Long>>()
        var ignoresRange = false
        /** The next reply's body breaks after this many bytes, once. */
        var dropAfter: Int? = null
        var status: Int? = null

        override fun get(url: String, from: Long): PetModelDownload.Reply {
            asked += url to from
            status?.let { return PetModelDownload.Reply(it, emptyMap(), ByteArrayInputStream(ByteArray(0))) }
            if (url == PetModelFile.URL) return PetModelDownload.Reply(302, mapOf("location" to ASSET), ByteArrayInputStream(ByteArray(0)))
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

    private fun download(server: GitHub, size: Long = brain.size.toLong(), stopped: () -> Boolean = { false }): Boolean =
        PetModelDownload(part(), size, server).run(PetModelFile.URL, stopped) { }

    @Test
    fun resumesFromAPartialFileWithARangeRequest() {
        part().writeBytes(brain.copyOf(120_000))
        val github = GitHub()
        assertTrue(download(github))
        // The release link first, then the file server it redirects to, asked only for the rest.
        assertEquals(listOf(PetModelFile.URL to 120_000L, ASSET to 120_000L), github.asked)
        assertArrayEquals(brain, part().readBytes())
    }

    @Test
    fun carriesOnFromWhereADropLeftIt() {
        val github = GitHub().apply { dropAfter = 70_000 }
        try {
            download(github)
            fail("the drop should end this go")
        } catch (dropped: IOException) {
            // Expected: the service waits a little and calls again.
        }
        assertEquals(70_000L, part().length())
        assertTrue(download(github))
        assertEquals(70_000L, github.asked.last().second)
        assertArrayEquals(brain, part().readBytes())
    }

    @Test
    fun startsAgainWhenTheServerIgnoresTheRange() {
        part().writeBytes(brain.copyOf(100_000))
        assertTrue(download(GitHub().apply { ignoresRange = true }))
        assertArrayEquals(brain, part().readBytes())
    }

    @Test
    fun aWholePartNeedsNoDownload() {
        part().writeBytes(brain)
        val github = GitHub()
        assertTrue(download(github))
        assertTrue(github.asked.isEmpty())
    }

    @Test
    fun stoppingKeepsWhatCame() {
        var reads = 0
        assertFalse(download(GitHub(), stopped = { reads++ > 2 }))
        assertTrue(part().length() in 1 until brain.size)
    }

    @Test
    fun aFileOfAnotherSizeIsRefused() {
        // This version knows a 300,000-byte brain; the server has a bigger one (a newer brain, say).
        part().writeBytes(brain.copyOf(1_000))
        assertThrows<PetModelDownload.WrongFile> { download(GitHub(brain + ByteArray(10))) }
        assertThrows<PetModelDownload.WrongFile> { download(GitHub(brain.copyOf(500))) }
    }

    @Test
    fun missingIsUnavailableButAServerErrorIsRetried() {
        assertThrows<PetModelDownload.Unavailable> { download(GitHub().apply { status = 404 }) }
        val error = assertThrows<IOException> { download(GitHub().apply { status = 503 }) }
        assertFalse(error is PetModelDownload.Unavailable)
    }

    @Test
    fun redirectsAreFollowedOnlyToGitHub() {
        assertEquals(ASSET, PetModelDownload.next(PetModelFile.URL, ASSET))
        assertNull(PetModelDownload.next(PetModelFile.URL, "https://example.com/pet-brain-q4_k_m.gguf"))
        assertNull(PetModelDownload.next(PetModelFile.URL, "http://release-assets.githubusercontent.com/x"))
        assertNull(PetModelDownload.next(PetModelFile.URL, "https://github.com.example.com/x"))
        assertNull(PetModelDownload.next(PetModelFile.URL, "https://release-assets.githubusercontent.com:8443/x"))
        assertNull(PetModelDownload.next(PetModelFile.URL, null))
        // A relative one stays on GitHub.
        assertEquals("https://github.com/elsewhere", PetModelDownload.next(PetModelFile.URL, "/elsewhere"))
        assertTrue(PetModelDownload.allowed(URI(PetModelFile.URL)))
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
    fun theRealBrainsNumbersAgree() {
        assertEquals(986_054_688L, PetModelFile.SIZE)
        assertEquals(64, PetModelFile.SHA256.length)
        assertTrue(PetModelFile.URL.endsWith("/${PetModelFile.NAME}"))
    }

    @Test
    fun notEnoughSpaceFailsBeforeAnythingMoves() {
        val mb = 1024L * 1024
        // The whole brain and 500 MB to spare: about 1.4 GB.
        assertEquals(PetModelFile.SIZE + 500 * mb, BrainOffer.needed(0))
        assertEquals(BrainOffer.Before.NO_SPACE, BrainOffer.before(free = 1_024 * mb, have = 0, metered = false, overMobileData = false))
        // Space is looked at first: no question about mobile data without room for it.
        assertEquals(BrainOffer.Before.NO_SPACE, BrainOffer.before(free = 1_024 * mb, have = 0, metered = true, overMobileData = false))
        // With 600 MB already here, the rest fits in 1 GB.
        assertEquals(BrainOffer.Before.GO, BrainOffer.before(free = 1_024 * mb, have = 600 * mb, metered = false, overMobileData = false))
        assertEquals(BrainOffer.Before.GO, BrainOffer.before(free = 4_096 * mb, have = 0, metered = false, overMobileData = false))
    }

    @Test
    fun mobileDataAsksFirstButMayGoAhead() {
        val plenty = 8_192L * 1024 * 1024
        assertEquals(BrainOffer.Before.ASK_MOBILE_DATA, BrainOffer.before(plenty, have = 0, metered = true, overMobileData = false))
        assertEquals(BrainOffer.Before.GO, BrainOffer.before(plenty, have = 0, metered = true, overMobileData = true))
    }

    @Test
    fun theOfferNeverShowsOnPhonesThatCantHoldHer() {
        val gb = 1024L * 1024 * 1024
        // What phones report: a "4 GB" phone about 3.6, a "6 GB" one about 5.5 (the system keeps some).
        assertFalse(BrainOffer.shows(totalRam = 3_600L * 1024 * 1024, hasBrain = false, comesAnotherWay = false))
        assertFalse(BrainOffer.shows(totalRam = 5_200L * 1024 * 1024, hasBrain = false, comesAnotherWay = false))
        assertTrue(BrainOffer.shows(totalRam = 5_500L * 1024 * 1024, hasBrain = false, comesAnotherWay = false))
        assertTrue(BrainOffer.shows(totalRam = 8 * gb, hasBrain = false, comesAnotherWay = false))
        // Nor once she has it, nor when the complete APK or an adb push brings it.
        assertFalse(BrainOffer.shows(totalRam = 8 * gb, hasBrain = true, comesAnotherWay = false))
        assertFalse(BrainOffer.shows(totalRam = 8 * gb, hasBrain = false, comesAnotherWay = true))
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
        /** What GitHub's release link redirects to (signature shortened). */
        const val ASSET = "https://release-assets.githubusercontent.com/github-production-release-asset/1512204464/" +
            "2b1658c2-5de0-48fc-9fd4-6a174f15a479?sp=r&sv=2018-11-09&sr=b&spr=https&se=2026-12-26T11%3A59%3A22Z" +
            "&rscd=attachment%3B+filename%3Dpet-brain-q4_k_m.gguf&rsct=application%2Foctet-stream&sig=AbC%2Bd%3D&jwt=eyJ.e30.x" +
            "&response-content-disposition=attachment%3B%20filename%3Dpet-brain-q4_k_m.gguf&response-content-type=application%2Foctet-stream"
    }
}
