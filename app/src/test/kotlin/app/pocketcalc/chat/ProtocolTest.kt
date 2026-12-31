package app.pocketcalc.chat

import app.pocketcalc.pairing.Invite
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.signal.libsignal.protocol.state.impl.InMemorySignalProtocolStore

/** Two simulated phones pairing and talking, with libsignal's in-memory store standing in for the vault. */
class ProtocolTest {
    private class Phone(onion: String) {
        val identity = Protocol.newIdentity()
        val store = InMemorySignalProtocolStore(identity.keyPair, identity.registrationId).also(Protocol::installPrekeys)
        // The invite goes through its real signed wire form, as scanning a QR code would.
        val invite: Invite = Invite.parse(Protocol.invite(store, identity, onion).sign(identity.authSeed))
        val id: UUID get() = identity.deviceId

        fun pairWith(other: Phone) = Protocol.establish(store, id, other.invite)
        fun send(to: Phone, text: String) = Protocol.encrypt(store, id, to.id, text.encodeToByteArray())
        fun receive(from: Phone, envelope: ByteArray) = Protocol.decrypt(store, id, from.id, envelope).decodeToString()
    }

    private val me = Phone("a".repeat(56) + ".onion")
    private val partner = Phone("b".repeat(56) + ".onion")

    @Test
    fun pairedPhonesTalkBothWays() {
        me.pairWith(partner)
        partner.pairWith(me)
        assertEquals("hi da", partner.receive(me, me.send(partner, "hi da")))
        assertEquals("hey 😊", me.receive(partner, partner.send(me, "hey 😊")))
        assertEquals("வணக்கம்", partner.receive(me, me.send(partner, "வணக்கம்")))
    }

    @Test
    fun simultaneousFirstMessagesBothDecrypt() {
        // Both send before either has heard from the other: Crypto Pigeon's offline PQXDH case.
        me.pairWith(partner)
        partner.pairWith(me)
        val fromMe = me.send(partner, "first from me")
        val fromPartner = partner.send(me, "first from partner")
        assertEquals("first from me", partner.receive(me, fromMe))
        assertEquals("first from partner", me.receive(partner, fromPartner))
        assertEquals("and again", partner.receive(me, me.send(partner, "and again")))
    }

    @Test
    fun ciphertextHidesLengthAndNeverRepeats() {
        me.pairWith(partner)
        val short = me.send(partner, "ok")
        val longer = me.send(partner, "a somewhat longer message, still under one bucket")
        // Padding to 256-byte buckets: both land in the same size class.
        assertEquals(short.size, longer.size)
        assertNotEquals(short.toList(), me.send(partner, "ok").toList())
    }

    @Test
    fun replayedMessagesAreRejected() {
        me.pairWith(partner)
        partner.pairWith(me)
        val envelope = me.send(partner, "once")
        partner.receive(me, envelope)
        assertThrows(Exception::class.java) { partner.receive(me, envelope) }
    }

    @Test
    fun aStrangerCannotReadTheMessages() {
        me.pairWith(partner)
        val stranger = Phone("c".repeat(56) + ".onion")
        stranger.pairWith(me)
        val envelope = me.send(partner, "only for you")
        assertThrows(Exception::class.java) { stranger.receive(me, envelope) }
    }

    @Test
    fun safetyNumbersMatchOnBothPhonesAndDifferForOthers() {
        val mine = Protocol.safetyNumber(me.id, me.identity.keyPair.publicKey, partner.id, partner.identity.keyPair.publicKey)
        val theirs = Protocol.safetyNumber(partner.id, partner.identity.keyPair.publicKey, me.id, me.identity.keyPair.publicKey)
        assertEquals(mine, theirs)
        assertTrue(mine.matches(Regex("\\d{60}")))
        val stranger = Phone("c".repeat(56) + ".onion")
        assertNotEquals(mine, Protocol.safetyNumber(me.id, me.identity.keyPair.publicKey, stranger.id, stranger.identity.keyPair.publicKey))
    }

    @Test
    fun wirePayloadsRoundTrip() {
        val id = UUID.randomUUID().toString()
        val text = WirePayload.Text(id, 1_766_418_000_000, "hi da 😊")
        assertEquals(text, WirePayload.decode(text.encode()))
        val reply = WirePayload.Text(id, 1_766_418_000_000, "yes!", replyTo = UUID.randomUUID().toString())
        assertEquals(reply, WirePayload.decode(reply.encode()))
        // A bad reference is dropped; the message itself still arrives.
        assertEquals(WirePayload.Text(id, 5, "hi", null), WirePayload.decode("""{"t":"text","id":"$id","at":5,"body":"hi","re":"x'; DROP"}""".encodeToByteArray()))
        assertEquals(WirePayload.Delivered(id), WirePayload.decode(WirePayload.Delivered(id).encode()))
        assertThrows(Exception::class.java) { WirePayload.decode("""{"t":"text","id":"x","at":1,"body":"b"}""".encodeToByteArray()) }
    }

    @Test
    fun locationAndSosRoundTrip() {
        val id = UUID.randomUUID().toString()
        val location = WirePayload.Location(id, 1_766_418_000_000, 13.0827, 80.2707, 12.5f, 54, 1_766_418_900_000)
        assertEquals(location, WirePayload.decode(location.encode()))
        assertEquals(WirePayload.LocationStop(id, 5), WirePayload.decode(WirePayload.LocationStop(id, 5).encode()))
        val sos = WirePayload.Sos(id, 7, 13.0827, 80.2707, 30f)
        assertEquals(sos, WirePayload.decode(sos.encode()))
        val noFix = WirePayload.Sos(id, 7, null, null, null)
        assertEquals(noFix, WirePayload.decode(noFix.encode()))
        val pet = WirePayload.Pet(id, 9, "adopt", "bunny", "Mochi")
        assertEquals(pet, WirePayload.decode(pet.encode()))
        assertEquals(WirePayload.Pet(id, 9, "hug", null, null), WirePayload.decode(WirePayload.Pet(id, 9, "hug", null, null).encode()))
        assertThrows(Exception::class.java) {
            WirePayload.decode("""{"t":"pet","id":"$id","at":1,"care":"DROP TABLE"}""".encodeToByteArray())
        }
        val shared = WirePayload.Shared(id, 5, "mood", """{"mood":"😊"}""")
        assertEquals(shared, WirePayload.decode(shared.encode()))
        assertThrows(Exception::class.java) {
            WirePayload.decode("""{"t":"shared","id":"$id","at":1,"kind":"mood","data":"not json"}""".encodeToByteArray())
        }
        val key = java.util.Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() })
        assertEquals(WirePayload.CallOffer(id, 3, key), WirePayload.decode(WirePayload.CallOffer(id, 3, key).encode()))
        assertEquals(WirePayload.CallEnd(id, 4, "busy"), WirePayload.decode(WirePayload.CallEnd(id, 4, "busy").encode()))
        assertThrows(Exception::class.java) { WirePayload.decode("""{"t":"call","id":"$id","at":1,"key":"short"}""".encodeToByteArray()) }
        val voice = WirePayload.Media(id, 6, "voice", 4_200, 0, 0, "0123456789abcdef", java.util.Base64.getEncoder().encodeToString(ByteArray(900) { it.toByte() }))
        assertEquals(voice, WirePayload.decode(voice.encode()))
        val photo = WirePayload.Media(id, 6, "photo", 0, 1280, 960, "", "AAAA")
        assertEquals(photo, WirePayload.decode(photo.encode()))
        assertThrows(Exception::class.java) { WirePayload.decode(photo.copy(kind = "video").encode()) }
        assertThrows(Exception::class.java) { WirePayload.decode(photo.copy(data = "A".repeat(WirePayload.MAX_MEDIA_CHARS + 1)).encode()) }
        assertThrows(Exception::class.java) { WirePayload.decode(voice.copy(wave = "<script>").encode()) }
        // A newer partner's new kind of payload is accepted and skipped, never a reason to stall the queue.
        assertEquals(WirePayload.Unknown(id, "voice"), WirePayload.decode("""{"t":"voice","id":"$id","at":1}""".encodeToByteArray()))
        // Out-of-range coordinates from a tampered or buggy phone are refused, not drawn.
        assertThrows(Exception::class.java) {
            WirePayload.decode("""{"t":"loc","id":"$id","at":1,"lat":91.0,"lon":0.0,"acc":1.0,"bat":5,"until":2}""".encodeToByteArray())
        }
    }

    @Test
    fun usedPrekeysAreReplacedAndLaterDeleted() {
        me.pairWith(partner)
        partner.pairWith(me)
        val paired = System.currentTimeMillis()
        assertTrue(Protocol.prekeysAreUsed(me.store, paired))
        // The first messages still start sessions; once both have been heard, they don't.
        partner.receive(me, me.send(partner, "one"))
        me.receive(partner, partner.send(me, "two"))
        val third = me.send(partner, "three")
        assertTrue(Protocol.isFromSession(third))
        val late = partner.send(me, "late")

        Protocol.installPrekeys(me.store, paired + 1)
        assertEquals(false, Protocol.prekeysAreUsed(me.store, paired))
        val fresh = Invite.parse(Protocol.invite(me.store, me.identity, me.invite.onionHost).sign(me.identity.authSeed))
        assertNotEquals(me.invite.signedPrekey.id, fresh.signedPrekey.id)
        assertNotEquals(me.invite.kyberPrekey.publicKey.toList(), fresh.kyberPrekey.publicKey.toList())

        assertEquals(emptyList<Int>(), Protocol.oldPrekeys(me.store, paired + 1_000))
        val old = Protocol.oldPrekeys(me.store, paired + 1 + Protocol.OLD_PREKEYS_MS)
        assertEquals(listOf(me.invite.signedPrekey.id), old)
        old.forEach(me.store::removeSignedPreKey)

        // The pair talks on without them; someone holding the old invite can no longer start anything.
        assertEquals("three", partner.receive(me, third))
        assertEquals("late", me.receive(partner, late))
        val stranger = Phone("c".repeat(56) + ".onion")
        stranger.pairWith(me)
        assertThrows(Exception::class.java) { me.receive(stranger, stranger.send(me, "hello")) }
        Protocol.establish(stranger.store, stranger.id, fresh)
        assertEquals("hello", me.receive(stranger, stranger.send(me, "hello")))
    }
}
