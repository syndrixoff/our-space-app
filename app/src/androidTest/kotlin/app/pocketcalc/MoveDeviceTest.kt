package app.pocketcalc

import androidx.test.platform.app.InstrumentationRegistry
import app.pocketcalc.crypto.Crypto
import app.pocketcalc.data.MessageStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** The part of a move only a phone can try: a database from another phone written again under this one's key. Uses its own folder. */
class MoveDeviceTest {
    @Test
    fun aDatabaseTakesOnTheNewPhonesKey() {
        val root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "move-test").apply { deleteRecursively() }
        val old = File(root, "old").apply { mkdirs() }
        val new = File(root, "new").apply { mkdirs() }
        try {
            val theirs = Crypto.random(32)
            val ours = Crypto.random(32)
            MessageStore.open(old, theirs).run {
                setMeta("my_name", "Amara")
                setMeta("activation", "tied to the old phone")
                close()
            }
            val into = MessageStore.incoming(new)
            MessageStore.whole(old).copyTo(into)
            MessageStore.adopt(into, theirs, ours)
            assertFalse(MessageStore.exists(new))
            MessageStore.install(new)
            assertThrows(Exception::class.java) { MessageStore.open(new, theirs).meta("my_name") }
            MessageStore.open(new, ours).run {
                assertEquals("Amara", meta("my_name"))
                assertNull(meta("activation"))
                close()
            }
            // One changed byte, and nothing is taken.
            val damaged = MessageStore.incoming(new)
            MessageStore.whole(old).copyTo(damaged)
            java.io.RandomAccessFile(damaged, "rw").use { it.seek(it.length() / 2); val b = it.read(); it.seek(it.length() / 2); it.write(b xor 1) }
            assertThrows(Exception::class.java) { MessageStore.adopt(damaged, theirs, ours) }
        } finally {
            root.deleteRecursively()
        }
    }
}
