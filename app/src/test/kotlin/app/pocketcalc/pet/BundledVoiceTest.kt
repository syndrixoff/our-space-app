package app.pocketcalc.pet

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BundledVoiceTest {
    @get:Rule val folder = TemporaryFolder()
    private val data = ByteArray(1024 * 1024 + 17) { it.toByte() }
    private val pin = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

    @Test fun installsAndReusesOnlyVerifiedBytes() {
        val dir = folder.root
        val release = File(dir, PetModelFile.NAME).apply { writeText("existing") }
        val installed = BundledVoice.prepare(dir, pin) { data.inputStream() }!!
        assertArrayEquals(data, installed.readBytes())
        assertEquals(installed, BundledVoice.prepare(dir, pin) { throw AssertionError("Reopened asset") })
        File(dir, BundledVoice.NAME + ".ok").delete()
        assertEquals(installed, BundledVoice.prepare(dir, pin) { null })
        installed.writeText("damaged")
        assertNull(BundledVoice.prepare(dir, pin) { null })
        assertEquals(installed, BundledVoice.prepare(dir, pin) { data.inputStream() })
        assertArrayEquals(data, installed.readBytes())
        assertEquals("existing", release.readText())
    }

    @Test fun missingOrWrongAssetDoesNotReplacePriorVoice() {
        val dir = folder.root
        val installed = BundledVoice.prepare(dir, pin) { data.inputStream() }!!
        val other = "a".repeat(64)
        assertNull(BundledVoice.prepare(dir, other) { data.inputStream() })
        assertNull(BundledVoice.prepare(dir, other) { throw IOException("missing") })
        assertNull(BundledVoice.prepare(dir, "") { throw AssertionError("No pin") })
        assertArrayEquals(data, installed.readBytes())
        assertFalse(File(dir, BundledVoice.NAME + ".part").exists())
    }

    @Test fun interruptedSetupCanResumeWithNoReleaseInstalled() {
        val dir = File(folder.root, "new")
        assertNull(BundledVoice.prepare(dir, "invalid") { data.inputStream() })
        assertFalse(dir.exists())
        assertNull(BundledVoice.prepare(dir, pin) { null })
        val part = File(dir, BundledVoice.NAME + ".part").apply { writeText("partial") }
        val installed = BundledVoice.prepare(dir, pin) {
            assertFalse(part.exists())
            data.inputStream()
        }
        assertArrayEquals(data, installed!!.readBytes())
    }
}
