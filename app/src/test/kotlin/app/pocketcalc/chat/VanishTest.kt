package app.pocketcalc.chat

import java.io.File
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VanishTest {
    private var now = 1_000_000L
    private val room = VanishRoom { now }
    private fun id() = UUID.randomUUID().toString()
    private fun theirs(body: String = "psst", seconds: Int = 10) = WirePayload.Vanish(id(), 5, seconds, body)
    private val texts get() = room.messages.value.map { it.body }

    @Test
    fun itsTimeStartsOnlyWhenItsRead() {
        val message = theirs()
        room.received(message, null)
        now += 60 * 60_000L
        room.sweep()
        assertEquals(listOf("psst"), texts)
        assertTrue(room.read(message.id))
        assertFalse("only told once", room.read(message.id))
        now += 9_999
        room.sweep()
        assertEquals(listOf("psst"), texts)
        now += 1
        assertNull(room.sweep())
        assertEquals(emptyList<String>(), texts)
    }

    @Test
    fun oursGoesWhenTheyveReadIt() {
        val message = theirs("mine")
        room.sent(message, null, VanishRoom.Waiting("e1", message.id, byteArrayOf(1, 2), 7))
        assertEquals(VanishMessage.State.WAITING, room.messages.value.single().state)
        room.delivered("e1")
        assertEquals(VanishMessage.State.DELIVERED, room.messages.value.single().state)
        assertEquals(emptyList<Any>(), room.line())
        room.readByThem(setOf(message.id))
        assertEquals(now + 10_000, room.sweep())
        now += 10_000
        room.sweep()
        assertEquals(emptyList<String>(), texts)
    }

    @Test
    fun aPhotoIsWipedWhenItGoes() {
        val jpeg = byteArrayOf(9, 9, 9)
        val message = theirs("")
        room.received(message, jpeg)
        room.read(message.id)
        now += 10_000
        room.sweep()
        assertArrayEquals(byteArrayOf(0, 0, 0), jpeg)
    }

    @Test
    fun unreadOnesGoAfterADayAndAnUnsentOneIsNeverSentThen() {
        val message = theirs("late")
        room.sent(message, null, VanishRoom.Waiting("e1", message.id, byteArrayOf(1), 7))
        now += VanishRoom.UNREAD_MS
        room.sweep()
        assertEquals(emptyList<String>(), texts)
        assertEquals(emptyList<Any>(), room.line())
    }

    @Test
    fun aFullLockEndsEverything() {
        val sealed = byteArrayOf(5, 5)
        room.received(theirs("a"), null)
        room.sent(theirs("b"), null, VanishRoom.Waiting("e", "m", sealed, 7))
        room.clear()
        assertEquals(emptyList<String>(), texts)
        assertEquals(emptyList<Any>(), room.line())
        assertArrayEquals(byteArrayOf(0, 0), sealed)
    }

    @Test
    fun theSameOneTwiceCountsOnce() {
        val message = theirs()
        room.received(message, null)
        room.received(message, null)
        assertEquals(1, texts.size)
    }

    @Test
    fun oursTheirPhoneLostUnreadGoesAgainOnce() {
        val delivered = theirs("still unread")
        val read = theirs("already read")
        val sending = theirs("not out yet")
        room.sent(delivered, null, VanishRoom.Waiting("e1", delivered.id, byteArrayOf(1), 7))
        room.sent(read, null, VanishRoom.Waiting("e2", read.id, byteArrayOf(2), 8))
        room.sent(sending, null, VanishRoom.Waiting("e3", sending.id, byteArrayOf(3), 9))
        room.delivered("e1")
        room.delivered("e2")
        room.readByThem(setOf(read.id))
        // Only one that got there and hasn't been read: a read one is over, an unsent one is still on its way.
        assertEquals(listOf(delivered.id), room.unreadByThem().map { it.id })

        room.resend(delivered.id, VanishRoom.Waiting("e4", delivered.id, byteArrayOf(4), 10))
        assertEquals(VanishMessage.State.WAITING, room.messages.value.first { it.id == delivered.id }.state)
        assertEquals(listOf("e3", "e4"), room.line().map { it.envelopeId })
        // Asked again before it went: not queued twice, and the spare envelope is wiped.
        val spare = byteArrayOf(5, 5)
        room.resend(delivered.id, VanishRoom.Waiting("e5", delivered.id, spare, 11))
        assertEquals(listOf("e3", "e4"), room.line().map { it.envelopeId })
        assertArrayEquals(byteArrayOf(0, 0), spare)
        // Its day still counts from when it was first sent.
        now += VanishRoom.UNREAD_MS
        room.sweep()
        assertFalse(room.messages.value.any { it.id == delivered.id })
        assertFalse(room.line().any { it.messageId == delivered.id })
    }

    @Test
    fun itTravelsAndComesBackTheSame() {
        val words = theirs("hi da 😊")
        assertEquals(words, WirePayload.decode(words.encode()))
        val photo = WirePayload.Vanish(id(), 5, 60, "", "aGVsbG8=", 4, 3)
        assertEquals(photo, WirePayload.decode(photo.encode()))
        val read = WirePayload.VanishRead(id(), 6, listOf(id(), id()))
        assertEquals(read, WirePayload.decode(read.encode()))
    }

    /** The promise itself: nothing that stores, reads or learns from the chat may even know this exists. */
    @Test
    fun nothingThatReadsOrStoresTheChatKnowsAboutIt() {
        val sources = File("src/main/kotlin/app/pocketcalc").walkTopDown().filter { it.extension == "kt" }.toList()
        assertTrue(sources.size > 50)
        val allowed = setOf("VanishRoom.kt", "Messenger.kt", "Wire.kt", "VanishScreen.kt", "ChatScreen.kt")
        val knowing = sources.filter { "vanish" in it.readText().lowercase() }.map { it.name }.toSet()
        assertEquals("only these may touch disappearing messages", allowed, knowing)
        // And the room has no way to write anything down.
        val room = sources.single { it.name == "VanishRoom.kt" }.readText()
        for (word in listOf("db.", "SQLite", "File(", "SharedPreferences", "Log.", "import android", "println")) assertFalse(word, word in room)
    }
}
