package app.pocketcalc.data

import app.pocketcalc.ui.panicProblem
import app.pocketcalc.ui.tooClose
import app.pocketcalc.disguise.SecretCode
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EraseTest {
    @get:Rule val folder = TemporaryFolder()

    private fun file(path: String) = File(folder.root, path).apply { parentFile!!.mkdirs(); writeText("x") }

    @Test
    fun onlyWhatTheCoverShowsStays() {
        for (path in listOf("no_backup/v.bin", "no_backup/s.db", "no_backup/tor/keys/a", "no_backup/pet/m.litertlm", "files/a/b/c", "cache/x", "shared_prefs/settings.xml", "app_webview/Default/y")) file(path)
        val notes = file("shared_prefs/notes.xml")
        val mark = file("no_backup/e.bin")
        assertTrue(Erase.empty(folder.root, setOf(notes, mark)))
        val left = folder.root.walk().filter { it.isFile }.map { it.name }.toSet()
        assertEquals(setOf("notes.xml", "e.bin"), left)
        // Android expects its own folders to be there; ours inside them go.
        assertTrue(File(folder.root, "files").isDirectory)
        assertFalse(File(folder.root, "no_backup/tor").exists())
    }

    @Test
    fun aLinkOutOfTheAppIsNeverFollowed() {
        val outside = Files.createTempDirectory("outside")
        val kept = File(outside.toFile(), "kept").apply { writeText("x") }
        val link = File(folder.root, "files/link").apply { parentFile!!.mkdirs() }
        try {
            // Windows allows links only to some users.
            Assume.assumeTrue(runCatching { Files.createSymbolicLink(link.toPath(), outside) }.isSuccess)
            assertTrue(Erase.empty(folder.root))
            assertTrue(kept.exists())
            assertFalse(Files.exists(link.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
        } finally {
            outside.toFile().deleteRecursively()
        }
    }

    @Test
    fun thePanicCodeIsNeverTheOtherOne() {
        assertNull(panicProblem("750216", "750216", isSecret = false))
        assertNotNull(panicProblem("750216", "750216", isSecret = true))
        assertNotNull(panicProblem(SecretCode.START, SecretCode.START, isSecret = false))
        assertNotNull(panicProblem("7502", "", isSecret = false))
        assertNotNull(panicProblem("750216", "750217", isSecret = false))
    }

    @Test
    fun oneSlipOfTheFingerErasesNothing() {
        for (slip in listOf("482913", "482914", "48291", "4829133", "842913", "482931", "1482913")) assertTrue(slip, tooClose("482913", slip))
        for (far in listOf("750216", "482904", "319284", "48291300", "483912")) assertFalse(far, tooClose("482913", far))
    }
}
