package app.pocketcalc.pet

import java.time.ZoneOffset
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class MochiV24Test {
    private val now = Instant.parse("2026-11-23T08:00:00Z").toEpochMilli()
    private class Vault : PetVault {
        val rows = mutableMapOf<String,String>()
        override fun read(key: String) = rows[key]
        override fun write(key: String, value: String) { rows[key] = value }
        override fun delete(key: String) { rows.remove(key) }
    }

    @Test fun existingAndNewVaultsMustOptIn() {
        val v = Vault()
        val k = PetKeeper(v)
        assertFalse(k.noticesChat)
        v.write(PetKeeper.NOTICES_CHAT,"0")
        assertFalse(k.noticesChat)
        v.write(PetKeeper.NOTICES_CHAT,"bad")
        assertFalse(k.noticesChat)
        k.noticesChat = true
        assertTrue(PetKeeper(v).noticesChat)
        k.noticesChat = false
        assertFalse(PetKeeper(v).noticesChat)
        val watch = ChatWatch()
        watch.next("tense", now)
        watch.clear()
        assertNull(watch.next("loving", now+3000))
    }

    @Test fun staleEventMustNotSpeakOrReplayAfterOptOut() {
        assertFalse(ChatWatch.fits(PetCue.MADE_UP, "tense"))
        assertFalse(ChatWatch.fits(PetCue.CHAT_TENSE, "loving"))
        assertFalse(ChatWatch.fits(PetCue.CHAT_TENSE, null))
        assertTrue(ChatWatch.fits(PetCue.MADE_UP, "cheerful"))
        assertTrue(ChatWatch.fits(PetCue.HUGGED, null))
        val keeper = PetKeeper(Vault())
        keeper.noticesChat = true
        assertEquals(PetCue.CHAT_TENSE, keeper.chatWatch.next("tense", now))
        keeper.chatWatch.next(null, now + 1)
        assertNull(keeper.chatWatch.next("tense", now + 2))
        keeper.noticesChat = false
        keeper.noticesChat = true
        assertNull(keeper.chatWatch.next("loving", now + 3))
    }

    @Test fun angerAndContextAreDifferentSignals() {
        fun analyze(vararg lines: String): Tone =
            LocalTone.analyze(lines.mapIndexed { i,s -> ToneTurn(i%2==0,now-4+i,s) },now) { error("missing optional model") }
        assertEquals(Tone(null,null),analyze("Our manager is so annoying","I am angry too","That meeting made me angry","I'm here"))
        assertEquals(Tone("tense",null),analyze("You ignored my request","Can we discuss that","It upset me","Give me a minute"))
        assertEquals(Tone(null,null),analyze("I'm not angry at you","No problem","Thanks","OK"))
        assertEquals(Tone("tense","tense"),analyze("I'm angry at you","I'm angry with you too","I'm so angry","We need a minute"))
    }

    @Test fun firstVisitsAndReturnSurviveReload() {
        val vault = Vault()
        fun visit(offset: Long) = PetKeeper(vault, ZoneOffset.UTC).withMemory { it.opening(now + offset * 3600000L) }
        assertEquals(PetCue.GOOD_MORNING,visit(0))
        assertEquals(PetCue.OPENED_APP,visit(1))
        assertEquals(PetCue.GOODNIGHT,visit(14))
        assertEquals(PetCue.OPENED_APP,visit(15))
        assertEquals(PetCue.LONG_ABSENCE,visit(24*9L))
        assertEquals(PetCue.OPENED_APP,visit(24*9L+1))
        PetKeeper(vault).forgetEverything()
        assertEquals(PetCue.GOOD_MORNING,visit(24*9L+2))
    }

    @Test fun needsAndPresenceAreEdgesAndBurstsDontSpam() {
        val events = PetTransitions()
        assertNull(events.update(74,21,12,false,true,now))
        assertEquals(PetCue.HUNGRY, events.update(75,21,12,false,true,now))
        assertNull(events.update(85,21,12,false,true,now))
        assertEquals(PetCue.SLEEPY,events.update(85,20,12,false,true,now))
        assertNull(events.update(42,80,14,false,true,now))
        assertEquals(PetCue.PARTNER_CAME_ONLINE,events.update(42,80,14,true,true,now))
        assertNull(events.social(PetCue.MESSAGE_RECEIVED,now+300))
        assertEquals(PetCue.MESSAGE_RECEIVED,events.social(PetCue.MESSAGE_RECEIVED,now+120000))
        assertNull(events.update(42,80,14,false,false,now+240000))
        assertNull(events.update(42,80,14,true,false,now+240000))
    }

    @Test fun messageAlertsDoNotOrderAnyoneToAnswer() {
        val check = PetLines.Check("message_received", 8, "evening", 32, 84, null, emptyList(), emptyList(), listOf("Kai"))
        for (line in listOf("A message arrived. Read it, Kai.", "Kai, please go read it!", "Reply now.", "Text back!")) {
            assertEquals(Rejection.BANNED, PetLines.wordsRejection(line, check, repeats = false))
            assertEquals(Rejection.BANNED, PetLines.wordsRejection(line, check, repeats = true))
        }
        assertNull(PetLines.wordsRejection("A message arrived. No need to reply.", check, repeats = true))
        assertEquals("A message arrived.", PetLines.fallback(
            mapOf("message_received/partner" to listOf("Go read it!", "A message arrived.")),
            "message_received", "partner", Names(null, null), 8, "bunny", false, emptyList(), emptyList()))
    }

    @Test fun memoriesCannotInventActivities() {
        fun ok(s:String) = PetRules.isGrounded(s,"hugged",2,14,"rare","fed")
        assertFalse(ok("We played yesterday!"))
        assertFalse(ok("We normally play together."))
        assertFalse(ok("Usually you visit after lunch."))
        assertTrue(ok("Thanks for feeding me yesterday."))
    }

    @Test fun wordsPersistAndCanBeRemoved() {
        val v=Vault()
        PetKeeper(v).withMemory { assertTrue(it.teach("Blue kite")) }
        PetKeeper(v).withMemory { assertEquals(listOf("blue kite"),it.likes()); it.unteach("blue kite") }
        assertTrue(PetKeeper(v).withMemory { it.likes().isEmpty() })
    }
}
