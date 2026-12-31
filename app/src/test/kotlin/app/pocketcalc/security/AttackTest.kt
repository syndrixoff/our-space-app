package app.pocketcalc.security

import app.pocketcalc.call.DirectPath
import app.pocketcalc.call.VideoFrame
import app.pocketcalc.call.VideoPieces
import app.pocketcalc.chat.LinkPreview
import app.pocketcalc.chat.Protocol
import app.pocketcalc.chat.WirePayload
import app.pocketcalc.crypto.Ed25519
import app.pocketcalc.crypto.EnvelopePadding
import app.pocketcalc.importing.ChatExport
import app.pocketcalc.importing.WhatsAppParser
import app.pocketcalc.pairing.Invite
import app.pocketcalc.pairing.PairCode
import app.pocketcalc.pairing.PairRequest
import app.pocketcalc.transport.PeerAuth
import app.pocketcalc.transport.TimedInput
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.signal.libsignal.protocol.state.impl.InMemorySignalProtocolStore

/**
 * What someone hostile could send this phone: damaged, forged, repeated and oversized input of every kind. Refusing it is
 * fine; taking it, hanging, or failing with something the app doesn't catch is not. The same input every run.
 */
class AttackTest {
    private val random = Random(20261231)

    private class Phone(letter: Char) {
        val identity = Protocol.newIdentity()
        val id: UUID get() = identity.deviceId
        val store = InMemorySignalProtocolStore(identity.keyPair, identity.registrationId).also(Protocol::installPrekeys)
        val signed = Protocol.invite(store, identity, "$letter".repeat(56) + ".onion").sign(identity.authSeed)
    }

    /** One to four small damages: a byte changed, cut out, doubled or put in, or the end cut off. */
    private fun damage(of: ByteArray): ByteArray {
        var bytes = of
        repeat(1 + random.nextInt(4)) {
            if (bytes.isEmpty()) return bytes
            val at = random.nextInt(bytes.size)
            bytes = when (random.nextInt(5)) {
                0 -> bytes.copyOf().also { it[at] = random.nextInt(256).toByte() }
                1 -> bytes.copyOfRange(0, at) + bytes.copyOfRange(minOf(bytes.size, at + 1 + random.nextInt(8)), bytes.size)
                2 -> bytes.copyOfRange(0, at) + bytes.copyOfRange(at, minOf(bytes.size, at + 1 + random.nextInt(40))) + bytes.copyOfRange(at, bytes.size)
                3 -> bytes.copyOfRange(0, at) + TOKENS[random.nextInt(TOKENS.size)].encodeToByteArray() + bytes.copyOfRange(at, bytes.size)
                else -> bytes.copyOf(at)
            }
        }
        return bytes
    }

    /** Runs [work]; only an Exception may come out of it, which the app catches everywhere. An Error would end the app. */
    private fun refuses(work: () -> Unit): Boolean = try {
        work()
        false
    } catch (refused: Exception) {
        true
    }

    private fun within(ms: Long, what: String, work: () -> Unit) {
        val started = System.nanoTime()
        work()
        val took = (System.nanoTime() - started) / 1_000_000
        assertTrue("$what took $took ms", took < ms)
    }

    @Test
    fun damagedMessagesNeverBreakTheirLimits() {
        val id = "0123abcd-0123-0123-0123-0123456789ab"
        val key = Base64.getEncoder().encodeToString(ByteArray(32))
        val good = listOf(
            WirePayload.Text(id, 1, "see you \"soon\" 😊", id), WirePayload.Delivered(id), WirePayload.Location(id, 1, 12.9, 77.6, 5f, 80, 9),
            WirePayload.LocationStop(id, 1), WirePayload.Sos(id, 1, 1.0, 2.0, 3f), WirePayload.Pet(id, 1, "feed", "bunny", "Mochi"),
            WirePayload.Shared(id, 1, "mood", "{\"a\":[1]}"), WirePayload.Media(id, 1, "photo", 0, 10, 10, "0f", "AAAA"),
            WirePayload.Vanish(id, 1, 60, "gone", "AAAA", 4, 4), WirePayload.VanishRead(id, 1, listOf(id)), WirePayload.CallOffer(id, 1, key),
            WirePayload.CallEnd(id, 1, "busy"), WirePayload.CallTrack(id, id, 0, 2, 5, "AAAA"), WirePayload.CallWords(id, id, "[]"), WirePayload.CallForget(id, id),
        ).map { it.encode() }
        good.forEach { WirePayload.decode(it) }
        var refused = 0
        repeat(ROUNDS) {
            val bytes = damage(good[random.nextInt(good.size)])
            if (refuses {
                    when (val p = WirePayload.decode(bytes)) {
                        is WirePayload.Location -> assertTrue(p.lat in -90.0..90.0 && p.lon in -180.0..180.0 && p.accuracy >= 0)
                        is WirePayload.Media -> assertTrue(p.width in 0..8192 && p.height in 0..8192 && p.durationMs in 0..180_000)
                        is WirePayload.Vanish -> assertTrue(p.seconds in 1..86_400)
                        is WirePayload.CallTrack -> assertTrue(p.part in 0 until p.parts && p.parts <= 200)
                        is WirePayload.VanishRead -> assertTrue(p.of.size <= 100)
                        else -> Unit
                    }
                }) refused++
        }
        assertTrue("$refused refused", refused > ROUNDS / 4)
    }

    @Test
    fun deepNestingIsRefusedBeforeItIsRead() {
        val id = "0123abcd-0123-0123-0123-0123456789ab"
        val deep = """{"t":"text","id":"$id","at":1,"body":"x","y":""" + "[".repeat(300_000)
        assertThrows(IllegalArgumentException::class.java) { WirePayload.decode(deep.encodeToByteArray()) }
        val inside = WirePayload.Shared(id, 1, "mood", "{\"a\":" + "[".repeat(2_000) + "]".repeat(2_000) + "}")
        assertThrows(IllegalArgumentException::class.java) { WirePayload.decode(inside.encode()) }
        // Brackets someone typed are only text.
        val typed = "[".repeat(5_000) + "\\\"{"
        assertEquals(typed, (WirePayload.decode(WirePayload.Text(id, 1, typed).encode()) as WirePayload.Text).body)
    }

    @Test
    fun noChangeToAnInviteIsAccepted() {
        val signed = Phone('a').signed
        Invite.parse(signed)
        for (at in signed.indices) {
            val changed = signed.copyOf().also { it[at] = (it[at].toInt() xor (1 shl random.nextInt(8))).toByte() }
            assertTrue("byte $at", refuses { Invite.parse(changed) })
        }
        repeat(2_000) { damage(signed).let { if (!it.contentEquals(signed)) assertTrue(refuses { Invite.parse(it) }) } }
    }

    @Test
    fun damagedPairingRequestsAreRefusedOrMeanTheSame() {
        val me = Phone('a')
        val asker = Phone('b')
        val good = PairRequest.body(me.id, asker.signed, "Sam")
        assertEquals(asker.id, PairRequest.parse(good, asker.id.toString(), me.id)?.deviceId)
        repeat(3_000) {
            val bytes = damage(good)
            val taken = PairRequest.parse(bytes, asker.id.toString(), me.id)
            if (taken != null) assertTrue(taken.deviceAuthKey.contentEquals(asker.identity.authKey))
            PairRequest.parseAnswer(bytes)
            PairRequest.nameIn(bytes)?.let { assertTrue(it.codePointCount(0, it.length) <= PairRequest.MAX_NAME) }
            PairCode.decode(bytes.decodeToString())
        }
        // Someone else's valid invite under the asker's name.
        assertNull(PairRequest.parse(PairRequest.body(me.id, Phone('c').signed, "Sam"), asker.id.toString(), me.id))
        assertNull(PairRequest.parse(PairRequest.body(UUID.randomUUID(), asker.signed, "Sam"), asker.id.toString(), me.id))
    }

    @Test
    fun noChangedMessageDecryptsAndTheChatGoesOn() {
        val a = Phone('a')
        val b = Phone('b')
        Protocol.establish(a.store, a.id, Invite.parse(b.signed))
        Protocol.establish(b.store, b.id, Invite.parse(a.signed))
        // The first carries the key agreement, later ones don't.
        repeat(2) { round ->
            val envelope = Protocol.encrypt(a.store, a.id, b.id, "round $round".encodeToByteArray())
            repeat(400) {
                val changed = damage(envelope)
                if (!changed.contentEquals(envelope)) refuses {
                    assertEquals("round $round", Protocol.decrypt(b.store, b.id, a.id, changed).decodeToString())
                    throw AssertionError("a changed message was accepted")
                }
            }
            assertEquals("round $round", Protocol.decrypt(b.store, b.id, a.id, envelope).decodeToString())
            val back = Protocol.encrypt(b.store, b.id, a.id, "back".encodeToByteArray())
            assertEquals("back", Protocol.decrypt(a.store, a.id, b.id, back).decodeToString())
        }
    }

    @Test
    fun aSwappedIdentityIsRefusedAndRecognised() {
        val me = Phone('a')
        val partner = Phone('b')
        Protocol.establish(me.store, me.id, Invite.parse(partner.signed))
        Protocol.establish(partner.store, partner.id, Invite.parse(me.signed))
        Protocol.decrypt(me.store, me.id, partner.id, Protocol.encrypt(partner.store, partner.id, me.id, "hi".encodeToByteArray()))
        // Another identity key, sent in the partner's name.
        val thief = Phone('c')
        Protocol.establish(thief.store, partner.id, Invite.parse(me.signed))
        val forged = Protocol.encrypt(thief.store, partner.id, me.id, "it's me".encodeToByteArray())
        val why = assertThrows(Exception::class.java) { Protocol.decrypt(me.store, me.id, partner.id, forged) }
        assertTrue(why.toString(), Protocol.isChangedIdentity(why))
        val broken = assertThrows(Exception::class.java) { Protocol.decrypt(me.store, me.id, partner.id, byteArrayOf(2, 1, 2, 3)) }
        assertFalse(Protocol.isChangedIdentity(broken))
    }

    @Test
    fun aRequestSignedForOneThingIsNoGoodForAnother() {
        val seed = Ed25519.generateSeed()
        val key = Ed25519.publicKey(seed)
        val nonce = PeerAuth.newNonce()
        val body = "hello".encodeToByteArray()
        val signature = PeerAuth.sign(seed, "me", 5, nonce, "POST", PeerAuth.PING_PATH, body)
        assertTrue(PeerAuth.verify(key, signature, "me", 5, nonce, "POST", PeerAuth.PING_PATH, body))
        assertFalse(PeerAuth.verify(key, signature, "you", 5, nonce, "POST", PeerAuth.PING_PATH, body))
        assertFalse(PeerAuth.verify(key, signature, "me", 6, nonce, "POST", PeerAuth.PING_PATH, body))
        assertFalse(PeerAuth.verify(key, signature, "me", 5, PeerAuth.newNonce(), "POST", PeerAuth.PING_PATH, body))
        assertFalse(PeerAuth.verify(key, signature, "me", 5, nonce, "POST", PeerAuth.CALL_PATH, body))
        assertFalse(PeerAuth.verify(key, signature, "me", 5, nonce, "POST", PeerAuth.PING_PATH, "hellO".encodeToByteArray()))
        repeat(2_000) {
            val changed = damage(signature.encodeToByteArray()).decodeToString()
            if (changed != signature) assertFalse(changed, PeerAuth.verify(key, changed, "me", 5, nonce, "POST", PeerAuth.PING_PATH, body))
        }
    }

    @Test
    fun aConnectionThatDripsIsCutOff() {
        var clock = 0L
        val waits = ArrayList<Int>()
        // A byte every 10 seconds: always inside a socket's 15 s, so it could go on for ever.
        val drip = object : InputStream() {
            override fun read(): Int { clock += 10_000; return 'a'.code }
        }
        val timed = TimedInput(drip, { waits += it }, { clock }).apply { within(15_000) }
        assertEquals('a'.code, timed.read())
        assertEquals('a'.code, timed.read())
        assertThrows(IOException::class.java) { timed.read() }
        assertEquals(listOf(15_000, 5_000), waits)
        // A call has no such limit, and sets the socket's timeout itself.
        timed.within(null)
        repeat(50) { timed.read() }
        assertEquals(2, waits.size)
    }

    @Test
    fun paddingAndVideoSurviveRubbish() {
        val padded = EnvelopePadding.encode("hello".encodeToByteArray())
        repeat(ROUNDS) { refuses { EnvelopePadding.decode(damage(padded)) } }
        val joiner = VideoPieces.Joiner()
        val pieces = VideoPieces.cut(0, VideoFrame(true, 640, 480, random.nextBytes(20_000)))!!
        repeat(ROUNDS) {
            joiner.add(damage(pieces[random.nextInt(pieces.size)]))?.let { assertTrue(it.width in 16..1920 && it.height in 16..1920) }
            joiner.add(random.nextBytes(random.nextInt(1_200)))
        }
        // And it still works afterwards.
        assertEquals(20_000, VideoPieces.cut(7, VideoFrame(true, 640, 480, ByteArray(20_000)))!!.mapNotNull(joiner::add).single().data.size)
    }

    @Test
    fun aFloodOfRubbishOnTheDirectPathGetsNoAnswer() {
        val key = random.nextBytes(32)
        val path = DirectPath(key, caller = false)
        val stranger = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 300 }
        val heard = AtomicInteger()
        try {
            thread(isDaemon = true) { path.receive { _, _ -> heard.incrementAndGet() } }
            repeat(5_000) {
                val rubbish = random.nextBytes(random.nextInt(1_400))
                stranger.send(DatagramPacket(rubbish, rubbish.size, InetAddress.getByName("127.0.0.1"), path.port))
            }
            // No reply: a scanner can't even tell something listens there.
            assertThrows(java.net.SocketTimeoutException::class.java) { stranger.receive(DatagramPacket(ByteArray(64), 64)) }
            assertEquals(0, heard.get())
            assertNull(path.peer)
        } finally {
            stranger.close()
            path.close()
        }
        assertTrue(DirectPath.decode("example.com 80\n1.2.3.4 99999\nlocalhost 1\n::1 x".encodeToByteArray()).isEmpty())
        repeat(5_000) { DirectPath.decode(damage("192.168.1.7 5000\n2001:db8::1 6000".encodeToByteArray())) }
    }

    @Test
    fun damagedImportsAreRefusedNotFatal() {
        val whatsapp = "22/12/26, 9:15 pm - Priya: see you soon\nstill her\n[23/12/2026, 21:15:03] Sam: ok\n".encodeToByteArray()
        val instagram = """{"title":"P","messages":[{"sender_name":"P","timestamp_ms":5,"content":"hi"},{"sender_name":"S","timestamp_ms":6,"photos":[]}]}""".encodeToByteArray()
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { it.putNextEntry(ZipEntry("../../WhatsApp Chat.txt")); it.write(whatsapp); it.closeEntry() }
        }.toByteArray()
        assertEquals(2, ChatExport.read(zip.inputStream()).single().messages.size)
        val kinds = listOf(whatsapp, instagram, zip)
        repeat(ROUNDS) { refuses { ChatExport.read(damage(kinds[random.nextInt(kinds.size)]).inputStream()) } }
        // One impossible date used to refuse the whole chat.
        assertEquals(1, WhatsAppParser.parse("22/12/26, 9:15 pm - Priya: hi\n31/2/26, 9:15 pm - Priya: never").messages.size)
    }

    @Test
    fun aSmallZipCannotFillThePhone() {
        val part = ByteArray(1024 * 1024) { 'a'.code.toByte() }
        val bomb = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                repeat(5) { n ->
                    zip.putNextEntry(ZipEntry("$n.txt"))
                    repeat(30) { zip.write(part) }
                    zip.closeEntry()
                }
            }
        }.toByteArray()
        // (Without the limit it would be refused too, but only after all of it was in memory.)
        assertEquals("file too large", assertThrows(IllegalArgumentException::class.java) { ChatExport.read(bomb.inputStream()) }.message)
    }

    @Test
    fun aHostilePageCannotHangThePreview() {
        val link = "https://example.com/"
        for (piece in listOf("<title", "<meta ", "<meta a=", "<title>", "&#", "a=\"", "<meta property=og:title content=\"")) {
            within(4_000, piece) { LinkPreview.read(link, piece.repeat(256 * 1024 / piece.length)) }
        }
        val page = """<html><head><title>Hi &amp; bye</title><meta property="og:title" content="A"><meta name="description" content="B"></head>""".encodeToByteArray()
        repeat(ROUNDS) { LinkPreview.read("https://site.org/a", damage(page).decodeToString())?.let { assertTrue(it.title.length <= 121) } }
        for (bad in listOf("http://a.org", "https://127.0.0.1/", "https://[::1]/", "https://localhost/", "https://u:p@a.org/", "https://a.onion/", "https://a.org:8080/", "https://2130706433/", "https://router.lan/")) {
            assertNull(bad, LinkPreview.place(bad))
        }
    }

    private companion object {
        const val ROUNDS = 20_000
        val TOKENS = listOf("{", "}", "[", "\"", "\\", "null", "-1", "1e999", "NaN", "\u0000", "😊", "99999999999999999999", ":", ",", "\n", "<", "&#x110000;", "%00", "../")
    }
}
