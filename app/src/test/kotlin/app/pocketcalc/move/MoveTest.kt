package app.pocketcalc.move

import java.io.Closeable
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Moving to a new phone, with both phones on this computer and someone in the middle. */
class MoveTest {
    @get:Rule val folder = TemporaryFolder()

    private val here = InetAddress.getByName("192.168.1.20")
    private val database = Random(7).nextBytes(150_000)
    private val dataKey = Random(8).nextBytes(32)

    private fun code(key: MoveKey, secret: ByteArray = ByteArray(16) { 5 }, addresses: List<InetAddress> = listOf(here)) =
        MoveCode(key.public, secret, 40123, addresses, MoveCode.Bluetooth(UUID.randomUUID(), 0x81))

    /** Two ends of a line, with [meddle] on what the old phone sends and [back] on what the new one answers. */
    private class Line(meddle: (InputStream) -> InputStream = { it }, back: (InputStream) -> InputStream = { it }) : Closeable {
        private val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val old = Socket().apply { connect(InetSocketAddress(server.inetAddress, server.localPort)) }
        val new: Socket = server.accept()
        init { for (s in listOf(old, new)) s.soTimeout = 5_000 }
        val newIn = meddle(new.getInputStream())
        val oldIn = back(old.getInputStream())
        override fun close() { old.close(); new.close(); server.close() }
    }

    private class Outcome(val sent: Result<MoveDeal.Sent>, val received: Result<Unit>, val stopped: Boolean, val used: ByteArray?, val left: Boolean)

    private fun move(line: Line, secretSeen: ByteArray? = null, schemaNew: Int = 9, empty: Boolean = true, checkFails: Boolean = false, holdDone: Boolean = false): Outcome = line.use {
        val key = MoveKey()
        val code = code(key)
        val file = folder.newFile().apply { writeBytes(database) }
        val into = File(folder.newFolder(), "s.new")
        var stopped = false
        var used: ByteArray? = null
        val new = CompletableFuture.supplyAsync {
            runCatching {
                val channel = MoveChannel.answer(line.newIn, line.new.getOutputStream(), key, code.secret)
                MoveDeal.receive(channel, into, schemaNew, empty, check = { f, k ->
                    assertArrayEquals(dataKey, k)
                    check(!checkFails) { "damaged" }
                    assertArrayEquals(database, f.readBytes())
                }, use = {
                    // Never while the old phone may still go on.
                    assertTrue(stopped)
                    used = it.readBytes()
                    if (holdDone) line.new.close()
                }, progress = {})
            }.also { r -> if (r.isFailure) line.new.close() }
        }
        val sent = runCatching {
            val seen = MoveCode(code.key, secretSeen ?: code.secret, code.port, code.addresses, code.bluetooth)
            val channel = MoveChannel.join(line.oldIn, line.old.getOutputStream(), seen)
            MoveDeal.send(channel, file, dataKey, 9, stop = { stopped = true }, progress = {})
        }
        if (sent.isFailure) line.old.close()
        val received = new.get(20, TimeUnit.SECONDS)
        Outcome(sent, received, stopped, used, into.exists())
    }

    @Test
    fun theCodeComesBackAsItWas() {
        val made = code(MoveKey(), addresses = listOf(here, InetAddress.getByName("fd12::7")))
        val read = MoveCode.read(made.text())!!
        assertArrayEquals(made.key, read.key)
        assertArrayEquals(made.secret, read.secret)
        assertEquals(made.port, read.port)
        assertEquals(made.addresses, read.addresses)
        assertEquals(made.bluetooth!!.service, read.bluetooth!!.service)
        assertEquals(made.bluetooth.psm, read.bluetooth.psm)
        assertNull(MoveCode.read(MoveCode(made.key, made.secret, 0, emptyList(), null).text())!!.bluetooth)
    }

    @Test
    fun aCodeNeverSendsAnyoneToTheInternet() {
        for (far in listOf("8.8.8.8", "2606:4700::1111", "127.0.0.1", "0.0.0.0", "224.0.0.1", "::1", "169.254.1.1")) {
            assertNull(far, MoveCode.read(code(MoveKey(), addresses = listOf(InetAddress.getByName(far))).text()))
        }
    }

    @Test
    fun otherCodesAndRubbishAreNotCodes() {
        val good = code(MoveKey()).text()
        assertNull(MoveCode.read(""))
        assertNull(MoveCode.read("https://example.com"))
        for (n in good.indices) assertNull("cut at $n", MoveCode.read(good.take(n)))
        assertNull(MoveCode.read(good + "AAAA"))
        val random = Random(3)
        repeat(3_000) { MoveCode.read("PCMOVE:" + java.util.Base64.getUrlEncoder().encodeToString(random.nextBytes(random.nextInt(200)))) }
    }

    @Test
    fun everythingArrives() {
        val outcome = move(Line())
        assertEquals(MoveDeal.Sent.DONE, outcome.sent.getOrThrow())
        assertTrue(outcome.received.isSuccess && outcome.stopped)
        assertArrayEquals(database, outcome.used)
    }

    @Test
    fun whoeverDidNotSeeTheScreenGetsNothing() {
        val outcome = move(Line(), secretSeen = ByteArray(16) { 6 })
        assertTrue(outcome.sent.isFailure && outcome.received.isFailure)
        assertFalse(outcome.stopped || outcome.left)
        assertNull(outcome.used)
    }

    @Test
    fun aRefusalChangesNothing() {
        for ((outcome, why) in listOf(
            move(Line(), schemaNew = 8) to MoveDeal.Refusal.OLDER_APP,
            move(Line(), empty = false) to MoveDeal.Refusal.NOT_EMPTY,
        )) {
            assertEquals(why, (outcome.sent.exceptionOrNull() as MoveDeal.Refused).why)
            assertFalse(outcome.stopped || outcome.left)
            assertNull(outcome.used)
        }
    }

    @Test
    fun aDamagedDatabaseIsNeverUsed() {
        val outcome = move(Line(), checkFails = true)
        assertTrue(outcome.sent.isFailure)
        assertFalse(outcome.stopped || outcome.left)
        assertNull(outcome.used)
    }

    @Test
    fun aLostGoodbyeLeavesItToTheOwner() {
        val outcome = move(Line(), holdDone = true)
        assertEquals(MoveDeal.Sent.UNSURE, outcome.sent.getOrThrow())
        assertTrue(outcome.stopped)
        assertArrayEquals(database, outcome.used)
    }

    /** Ends the stream after [cut] bytes, or flips a bit in that one. */
    private class Meddling(from: InputStream, private val cut: Long, private val flip: Boolean) : FilterInputStream(from) {
        private var at = 0L
        override fun read(): Int { val one = ByteArray(1); return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (!flip && at >= cut) return -1
            val n = `in`.read(b, off, if (flip) len else minOf(len.toLong(), cut - at).toInt())
            if (n > 0) {
                if (flip && cut in at until at + n) b[off + (cut - at).toInt()] = (b[off + (cut - at).toInt()].toInt() xor 4).toByte()
                at += n
            }
            return n
        }
    }

    /** Wherever the line is cut or touched, both phones are never the one in use, and at least one always has everything. */
    @Test
    fun thereIsNeverTwoOfYouWhereverItBreaks() {
        // Up to where each block starts and ends, going out: hello, offer, blocks of the file, end, go.
        val out = listOf<Long>(0, 5, 36, 37, 40, 58, 80, 125, 126, 5_000, 32_900, 100_000, 150_000, 150_150, 150_190, 150_205, 150_222, 150_230, 150_240, 150_260, 150_300)
        val back = listOf<Long>(0, 3, 10, 21, 30, 42, 50, 63, 70, 84, 90, 200)
        val seen = HashSet<String>()
        for (flip in listOf(false, true)) for ((way, points) in listOf("out" to out, "back" to back)) {
            points.parallelStream().forEach { at ->
                val meddle = { from: InputStream -> Meddling(from, at, flip) }
                val outcome = move(if (way == "out") Line(meddle = meddle) else Line(back = meddle))
                val where = "$way $at flip=$flip"
                val sent = outcome.sent.getOrNull()
                if (outcome.used != null) {
                    assertTrue("two of you: $where", outcome.stopped)
                    assertArrayEquals(where, database, outcome.used)
                } else assertNotEquals("nobody: $where", MoveDeal.Sent.DONE, sent)
                if (!outcome.stopped) assertTrue(where, outcome.sent.isFailure)
                // Stopped without knowing: the owner is asked.
                if (outcome.stopped && outcome.used == null) assertEquals(where, MoveDeal.Sent.UNSURE, sent)
                if (outcome.used == null) assertFalse("leftover: $where", outcome.left)
                synchronized(seen) { seen += "${outcome.stopped}${outcome.used != null}$sent" }
            }
        }
        // The cuts really reached every stage.
        assertTrue("$seen", seen.containsAll(listOf("falsefalsenull", "truefalseUNSURE", "truetrueUNSURE", "truetrueDONE")))
    }

    private fun channels(line: Line): Pair<MoveChannel, MoveChannel> {
        val key = MoveKey()
        val code = code(key)
        val new = CompletableFuture.supplyAsync { MoveChannel.answer(line.newIn, line.new.getOutputStream(), key, code.secret) }
        return MoveChannel.join(line.oldIn, line.old.getOutputStream(), code) to new.get(5, TimeUnit.SECONDS)
    }

    @Test
    fun anOfferOfTooMuchOrTooLittleIsRefused() {
        for (claimed in listOf(10L, 1_000L, 0L, -5L, Long.MAX_VALUE)) Line().use { line ->
            val (old, new) = channels(line)
            val into = File(folder.newFolder(), "s.new")
            val got = CompletableFuture.supplyAsync { runCatching { MoveDeal.receive(new, into, 9, true, { _, _ -> throw AssertionError("checked") }, { throw AssertionError("used") }, {}) }.also { line.new.close() } }
            runCatching {
                old.send(1, java.nio.ByteBuffer.allocate(48).putInt(1).putInt(9).putLong(claimed).put(dataKey).array())
                old.send(4, ByteArray(100))
                old.send(5)
            }
            val failed = got.get(10, TimeUnit.SECONDS).exceptionOrNull()
            assertTrue("$claimed: $failed", failed is IOException)
            assertFalse(into.exists())
        }
    }

    @Test
    fun aBlockCannotBePlayedAgain() {
        val captured = java.io.ByteArrayOutputStream()
        Line().use { line ->
            val key = MoveKey()
            val code = code(key)
            val tee = object : OutputStream() {
                val real = line.old.getOutputStream()
                override fun write(b: Int) { real.write(b) }
                override fun write(b: ByteArray, off: Int, len: Int) { captured.reset(); captured.write(b, off, len); real.write(b, off, len) }
            }
            val new = CompletableFuture.supplyAsync { MoveChannel.answer(line.newIn, line.new.getOutputStream(), key, code.secret) }
            val old = MoveChannel.join(line.oldIn, tee, code)
            val there = new.get(5, TimeUnit.SECONDS)
            old.send(4, "once".encodeToByteArray())
            assertEquals("once", there.receive().second.decodeToString())
            line.old.getOutputStream().write(captured.toByteArray())
            assertThrows(IOException::class.java) { there.receive() }
        }
    }

    @Test
    fun aStrangerCannotHoldTheLineOpen() {
        val line = Line()
        val watched = Watched(MoveLink(MoveWay.WIFI, line.new.getInputStream(), line.new.getOutputStream(), line.new), quietMs = 60_000, untilTrustedMs = 1_000)
        val drip = CompletableFuture.runAsync { runCatching { while (true) { line.old.getOutputStream().write(1); Thread.sleep(100) } } }
        val began = System.nanoTime()
        assertThrows(IOException::class.java) { while (watched.input.read() >= 0) Unit }
        assertTrue(System.nanoTime() - began < 4_000_000_000)
        watched.close()
        line.close()
        drip.get(5, TimeUnit.SECONDS)
    }

    @Test
    fun aKeyThatGivesTheSameAnswerForEveryoneIsRefused() {
        Line().use { line ->
            val got = CompletableFuture.supplyAsync { runCatching { MoveChannel.answer(line.newIn, line.new.getOutputStream(), MoveKey(), ByteArray(16)) } }
            line.old.getOutputStream().write("PCMV1".encodeToByteArray() + ByteArray(32))
            assertTrue(got.get(5, TimeUnit.SECONDS).exceptionOrNull() is IOException)
        }
    }
}
