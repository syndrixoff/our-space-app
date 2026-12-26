package app.pocketcalc.pet

import app.pocketcalc.chat.WirePayload
import app.pocketcalc.together.SharedItem
import java.io.File
import kotlin.random.Random
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PetNotesTest {
    private var n = 0
    private fun note(at: Long, byMe: Boolean, kind: Hidden = Hidden.NOTE, text: String? = "miss you") =
        SharedItem("n${n++}", at, byMe, PetNotes.NOTE, PetNotes.data(kind, text))
    private fun found(note: SharedItem, at: Long, byMe: Boolean) = SharedItem("f${n++}", at, byMe, PetNotes.FOUND, PetNotes.found(note.id))

    // What can be hidden

    @Test
    fun aNoteIsTrimmedCleanedAndAtMost200Characters() {
        assertEquals("see you at 8", PetNotes.clean("  see you at 8 \n"))
        assertNull(PetNotes.clean("   \n  "))
        assertEquals("line one\nline two", PetNotes.clean("line one\r\nline two"))
        assertEquals("no bell", PetNotes.clean("no\u0007 bell").let { it?.replace("  ", " ") })
        val long = "a".repeat(250)
        assertEquals(200, PetNotes.clean(long)!!.length)
        // An emoji is one character, not two.
        val hearts = "💕".repeat(200)
        assertEquals(hearts, PetNotes.clean(hearts))
        assertEquals(200, PetNotes.clean(hearts + "💕")!!.codePointCount(0, 400))
    }

    @Test(expected = IllegalArgumentException::class)
    fun aNoteNeedsWords() {
        PetNotes.data(Hidden.NOTE, "   ")
    }

    @Test
    fun everyKindGoesAndComesBack() {
        for (kind in Hidden.entries) {
            val item = note(1, byMe = false, kind = kind, text = if (kind == Hidden.NOTE) "you're my favourite" else null)
            val parsed = PetNotes.parse(item)!!
            assertEquals(kind, parsed.kind)
            assertEquals(if (kind == Hidden.NOTE) "you're my favourite" else null, parsed.text)
            assertFalse(parsed.byMe)
        }
    }

    @Test
    fun whatThisVersionDoesntUnderstandIsIgnored() {
        assertNull(PetNotes.parse(SharedItem("x", 1, false, PetNotes.NOTE, JSONObject().put("kind", "rocket"))))
        assertNull(PetNotes.parse(SharedItem("x", 1, false, PetNotes.NOTE, JSONObject())))
        assertNull(PetNotes.parse(SharedItem("x", 1, false, PetNotes.NOTE, JSONObject().put("kind", "note").put("text", "  "))))
        assertNull(PetNotes.parse(SharedItem("x", 1, false, "letter", JSONObject().put("kind", "note").put("text", "hi"))))
        // Too long from the other side: kept to 200 characters here too.
        val long = SharedItem("x", 1, false, PetNotes.NOTE, JSONObject().put("kind", "note").put("text", "b".repeat(500)))
        assertEquals(200, PetNotes.parse(long)!!.text!!.length)
    }

    @Test
    fun itTravelsAsAnOrdinarySharedItemThatAnOlderAppAccepts() {
        // The longest note there can be, all emoji, through the real wire format.
        val data = PetNotes.data(Hidden.NOTE, "🌸".repeat(PetNotes.MAX_CHARS)).toString()
        for ((kind, json) in listOf(PetNotes.NOTE to data, PetNotes.FOUND to PetNotes.found(java.util.UUID.randomUUID().toString()).toString())) {
            val sent = WirePayload.Shared(java.util.UUID.randomUUID().toString(), 1_700_000_000_000L, kind, json)
            assertEquals(sent, WirePayload.decode(sent.encode()))
        }
    }

    // Where things stand

    @Test
    fun whatYourPartnerHidWaitsForYouOneAtATimeOldestFirst() {
        val first = note(10, byMe = false, text = "first")
        val second = note(20, byMe = false, text = "second")
        var state = PetNotes.state(listOf(second, first), emptyList())
        assertEquals("first", state.forMe!!.text)
        state = PetNotes.state(listOf(first, second), listOf(found(first, 30, byMe = true)))
        assertEquals("second", state.forMe!!.text)
        state = PetNotes.state(listOf(first, second), listOf(found(first, 30, byMe = true), found(second, 40, byMe = true)))
        assertNull(state.forMe)
    }

    @Test
    fun oneWaitingPerPersonAndYourPartnerSeesFoundOnlyOnceOpened() {
        val mine = note(10, byMe = true, kind = Hidden.FLOWER, text = null)
        var state = PetNotes.state(listOf(mine), emptyList())
        assertEquals(mine.id, state.mine!!.id)
        assertFalse("one waiting at a time", state.canHide)
        assertNull("not found yet", state.mineFoundAt)
        // Their "found" arrives only when they've opened it.
        state = PetNotes.state(listOf(mine), listOf(found(mine, 50, byMe = false)))
        assertNull(state.mine)
        assertTrue(state.canHide)
        assertEquals(50L, state.mineFoundAt)
        // Your own "found" for your own note means nothing.
        state = PetNotes.state(listOf(mine), listOf(found(mine, 60, byMe = true)))
        assertFalse(state.canHide)
    }

    @Test
    fun whatYouFoundBecomesAKeepsakeNewestFirst() {
        val a = note(10, byMe = false, text = "a")
        val b = note(20, byMe = false, kind = Hidden.KISS, text = null)
        val waiting = note(30, byMe = false, text = "not yet")
        val mine = note(40, byMe = true, text = "mine")
        val state = PetNotes.state(listOf(a, b, waiting, mine), listOf(found(a, 100, true), found(b, 200, true), found(mine, 300, false)))
        assertEquals(listOf(b.id, a.id), state.keepsakes.map { it.note.id })
        assertEquals(listOf(200L, 100L), state.keepsakes.map { it.foundAt })
        assertEquals("not yet", state.forMe!!.text)
    }

    @Test
    fun forgettingKeepsakesTakesTheFoundNotesAndYourFoundMarksOnly() {
        val a = note(10, byMe = false, text = "a")
        val waiting = note(20, byMe = false, text = "still hidden")
        val mine = note(30, byMe = true, text = "mine")
        val foundA = found(a, 100, byMe = true)
        val theyFoundMine = found(mine, 200, byMe = false)
        val rows = PetNotes.keepsakeRows(listOf(a, waiting, mine), listOf(foundA, theyFoundMine))
        assertEquals(listOf(a.id), rows[PetNotes.NOTE])
        assertEquals(listOf(foundA.id), rows[PetNotes.FOUND])
        // After deleting them, nothing comes back as waiting, and what's still hidden stays hidden.
        val left = PetNotes.state(listOf(waiting, mine), listOf(theyFoundMine))
        assertEquals(emptyList<Keepsake>(), left.keepsakes)
        assertEquals("still hidden", left.forMe!!.text)
    }

    // Privacy

    @Test
    fun aNotesWordsNeverReachTheModelTheMemoryALogOrANotification() {
        val notes = File("src/main/kotlin/app/pocketcalc/pet/PetNotes.kt").readText()
        for (forbidden in listOf("PetMemory", "PetKeeper", "PetSpeaker", "PetBrain", "PetModel", "Llama", "Alerts", "Notification", "Log.")) {
            assertFalse("PetNotes mentions $forbidden", forbidden in notes)
        }
        // On receipt, the only shared kind that alerts is the "thinking of you" touch.
        val messenger = File("src/main/kotlin/app/pocketcalc/chat/Messenger.kt").readText()
        assertTrue(Regex("""if \(payload\.kind == app\.pocketcalc\.together\.Kinds\.TOUCH[^\n]*\) touched = true""").containsMatchIn(messenger))
        assertFalse(PetNotes.NOTE in messenger || PetNotes.FOUND in messenger)
    }

    // In her body

    @Test
    fun sheHidesItBehindHerBack() {
        val m = BunnyMotion(Random(1))
        m.startIdle(Idle.HUM)
        m.hidingSomething = true
        repeat(60) { m.advance(1f / 60) }
        assertTrue("arms behind her back", m.pose.armsBehind > 0.9f)
        assertEquals(BunnyFace.PLAYFUL, m.pose.face)
        m.hidingSomething = false
        repeat(60) { m.advance(1f / 60) }
        assertTrue("back to normal", m.pose.armsBehind < 0.1f)
    }
}
