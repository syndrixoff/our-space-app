package app.pocketcalc.pet

import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PetKeeperTest {
    private val zone: ZoneId = ZoneOffset.ofHoursMinutes(5, 30)
    private fun at(day: Int, hour: Int, minute: Int = 0) =
        LocalDateTime.of(2026, 12, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    /** The vault as the pet sees it: encrypted rows in the app, a map here. It can be locked, or fail to read. */
    private class FakeVault : PetVault {
        val rows = HashMap<String, String>()
        val touched = ArrayList<String>()
        var locked = false
        var broken = false
        private fun open() {
            check(!locked) { "vault is locked" }
            if (broken) throw RuntimeException("disk error")
        }
        override fun read(key: String): String? = open().let { rows[key] }
        override fun write(key: String, value: String) {
            open()
            touched += key
            rows[key] = value
        }
        override fun delete(key: String) {
            open()
            touched += key
            rows.remove(key)
        }
    }

    private var ids = 0
    private fun care(care: Care, at: Long, byMe: Boolean) = PetEvent("e${ids++}", at, byMe, care)
    private fun saved(vault: FakeVault): JSONArray = JSONObject(vault.rows.getValue(PetKeeper.MEMORY)).getJSONArray("events")

    // In the vault, and only there

    @Test
    fun theMemoryIsKeptInTheVault() {
        val vault = FakeVault()
        val keeper = PetKeeper(vault, zone)
        keeper.log(care(Care.FEED, at(20, 9), byMe = true))
        keeper.withMemory { it.teach("mango") }
        val events = saved(vault)
        assertEquals(1, events.length())
        assertEquals("""["fed","you",${at(20, 9)}]""", events.getJSONArray(0).toString())
        assertTrue("mango" in vault.rows.getValue(PetKeeper.MEMORY))
        assertTrue("only the pet's own keys: ${vault.touched}", vault.touched.all { it in PetKeeper.KEYS })
    }

    @Test
    fun theMemoryComesBackAfterTheNextUnlock() {
        val vault = FakeVault()
        PetKeeper(vault, zone).apply {
            log(care(Care.HUG, at(18, 21), byMe = false))
            withMemory { it.teach("mango") }
            names = Names("Sunny", "Kiwi")
        }
        // Lock drops the keeper; unlock makes a new one from the same vault.
        val again = PetKeeper(vault, zone)
        assertEquals(listOf("mango"), again.withMemory { it.likes() })
        assertEquals(Names("Sunny", "Kiwi"), again.names)
        val block = again.withMemory { it.build("hugged", at(20, 21)) }!!
        assertTrue(block, "\"days\":3" in block)
    }

    @Test
    fun aNewVaultStartsWithAnEmptyMemory() {
        val keeper = PetKeeper(FakeVault(), zone)
        assertNull("nothing to remember yet", keeper.withMemory { it.build("fed", at(20, 9)) })
        assertEquals(Names(null, null), keeper.names)
    }

    // Locked or unreadable: throw, never null, never wipe

    @Test
    fun aLockedVaultThrowsInsteadOfStartingEmpty() {
        val vault = FakeVault().apply { locked = true }
        assertThrows(IllegalStateException::class.java) { PetKeeper(vault, zone) }
        assertTrue(vault.touched.isEmpty())
    }

    @Test
    fun aKeeperOutlivingTheLockCannotReadOrWrite() {
        val vault = FakeVault()
        val keeper = PetKeeper(vault, zone)
        keeper.log(care(Care.FEED, at(20, 9), byMe = true))
        val before = vault.rows.toMap()
        vault.locked = true
        assertThrows(IllegalStateException::class.java) { keeper.names }
        assertThrows(IllegalStateException::class.java) { keeper.names = Names("Sunny", null) }
        assertThrows(IllegalStateException::class.java) { keeper.log(care(Care.HUG, at(20, 10), byMe = true)) }
        assertThrows(IllegalStateException::class.java) { keeper.forgetEverything() }
        assertEquals(before, vault.rows)
    }

    @Test
    fun anUnreadableVaultThrowsAndTheMemoryIsNotWiped() {
        val vault = FakeVault()
        PetKeeper(vault, zone).log(care(Care.FEED, at(20, 9), byMe = true))
        val memory = vault.rows.getValue(PetKeeper.MEMORY)
        vault.broken = true
        assertThrows(RuntimeException::class.java) { PetKeeper(vault, zone) }
        vault.broken = false
        assertEquals("still there for the next try", memory, vault.rows[PetKeeper.MEMORY])
    }

    @Test
    fun aDamagedMemoryThrowsAndIsNotOverwritten() {
        val vault = FakeVault().apply { rows[PetKeeper.MEMORY] = "{not json" }
        assertThrows(Exception::class.java) { PetKeeper(vault, zone) }
        assertEquals("{not json", vault.rows[PetKeeper.MEMORY])
        assertTrue(vault.touched.isEmpty())
    }

    // Nicknames

    @Test
    fun nicknamesAreKeptCleanInTheVault() {
        val vault = FakeVault()
        val keeper = PetKeeper(vault, zone)
        keeper.names = Names("  Sunny  ", "Ki\u0007wi")
        assertEquals("Sunny", vault.rows[PetKeeper.NICK_YOU])
        assertEquals("Kiwi", vault.rows[PetKeeper.NICK_PARTNER])
        keeper.names = Names("A really very long nickname indeed", "Zoë")
        assertEquals("A really very long n", keeper.names.you)
        assertEquals("Zoë", keeper.names.partner)
        keeper.names = Names("   ", "Kiwi")
        assertEquals(Names(null, "Kiwi"), keeper.names)
        assertFalse("a blank nickname leaves nothing behind", PetKeeper.NICK_YOU in vault.rows)
    }

    // Partner events: when they happened, and only once

    @Test
    fun partnerEventsAreLoggedWhenTheyHappened() {
        val vault = FakeVault()
        val happened = at(20, 8, 15)   // arrives at 9:00, after the partner's phone was offline
        PetKeeper(vault, zone).log(care(Care.HUG, happened, byMe = false))
        assertEquals("""["hugged","partner",$happened]""", saved(vault).getJSONArray(0).toString())
    }

    @Test
    fun theSameEventSyncedTwiceCountsOnce() {
        val vault = FakeVault()
        val keeper = PetKeeper(vault, zone)
        val hug = care(Care.HUG, at(20, 8, 15), byMe = false)
        keeper.log(hug)
        keeper.log(hug)
        keeper.log(hug.copy())
        assertEquals(1, saved(vault).length())
        keeper.log(care(Care.HUG, at(20, 8, 16), byMe = false))
        assertEquals("a second hug a minute later is a new event", 2, saved(vault).length())
    }

    @Test
    fun adoptingAndRenamingAreNotMemories() {
        val vault = FakeVault()
        val keeper = PetKeeper(vault, zone)
        keeper.log(care(Care.ADOPT, at(20, 9), byMe = true))
        keeper.log(care(Care.RENAME, at(20, 9, 1), byMe = false))
        assertFalse(PetKeeper.MEMORY in vault.rows)
    }

    // Forget everything

    @Test
    fun forgetEverythingClearsMemoryWordsRatingsAndNicknames() {
        val vault = FakeVault()
        val keeper = PetKeeper(vault, zone)
        keeper.log(care(Care.FEED, at(19, 9), byMe = true))
        keeper.log(care(Care.HUG, at(19, 21), byMe = false))
        keeper.withMemory { it.teach("mango") }
        keeper.names = Names("Sunny", "Kiwi")
        vault.rows[PetKeeper.RATINGS] = """{"liked":["So cozy."],"disliked":["Yawn."]}"""

        keeper.forgetEverything()

        assertEquals(0, saved(vault).length())
        assertEquals(emptyList<String>(), keeper.withMemory { it.likes() })
        assertNull("no memory block: she starts over", keeper.withMemory { it.build("fed", at(20, 9)) })
        assertFalse(PetKeeper.RATINGS in vault.rows)
        assertEquals(Names(null, null), keeper.names)
        // And it stays forgotten after the next unlock.
        val again = PetKeeper(vault, zone)
        assertEquals(emptyList<String>(), again.withMemory { it.likes() })
        assertEquals(Names(null, null), again.names)
    }

    // Nothing logged, nothing written outside the vault

    @Test
    fun thePetCodeNeverLogsAndItsMemoryNeverTouchesFiles() {
        val dir = File("src/main/kotlin/app/pocketcalc/pet")
        val logging = Regex("""android\.util\.Log|\bLog\.[a-z]+\(|println\(|printStackTrace\(|System\.(out|err)""")
        for (file in dir.listFiles { f -> f.extension == "kt" }!!) {
            assertFalse("${file.name} logs", logging.containsMatchIn(file.readText()))
        }
        val storage = Regex("""\bFile\(|FileOutputStream|writeText\(|SharedPreferences|getSharedPreferences|openFileOutput""")
        for (name in listOf("PetKeeper.kt", "PetMemory.kt", "PetSpeaker.kt", "PetLines.kt", "PetRules.kt")) {
            assertFalse("$name writes outside the vault", storage.containsMatchIn(File(dir, name).readText()))
        }
        val native = File("src/main/cpp/pet_llm.cpp").readText()
        assertFalse("the bridge logs", Regex("""__android_log|printf\(|LOG[a-z]?\(""").containsMatchIn(native))
    }
}
