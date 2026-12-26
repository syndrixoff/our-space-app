package app.pocketcalc.data

import android.content.ContentValues
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pocketcalc.crypto.Crypto
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** A backup made on one phone's database, restored into another's: SQLCipher only runs on a device. */
@RunWith(AndroidJUnit4::class)
class BackupDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = File(context.noBackupFilesDir, "backup-test").apply { deleteRecursively(); mkdirs() }
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun store(name: String) = MessageStore.open(File(dir, name).apply { mkdirs() }, Crypto.random(32))

    private fun MessageStore.message(uid: String, text: String, status: String? = "delivered", kind: String? = null) {
        db.insert("messages", null, ContentValues().apply {
            put("sent_at", 1_766_000_000_000L + uid.hashCode())
            put("from_me", 1)
            put("body", text)
            put("media", if (kind != null) 1 else 0)
            put("fingerprint", "fp-$uid")
            put("uid", uid)
            put("status", status)
            put("kind", kind)
        })
    }

    private fun MessageStore.texts(): List<String> =
        db.rawQuery("SELECT body FROM messages ORDER BY sent_at", arrayOf<String>()).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }

    private fun backupOf(store: MessageStore, passphrase: String = "a long test passphrase", code: String = "739148"): ByteArray =
        ByteArrayOutputStream().also { Backup.write(store, it, dir, passphrase, code) }.toByteArray()

    @Test
    fun aBackupBringsBackTheHistoryAndNothingElse() {
        val old = store("old")
        old.message("m1", "hello from the old phone")
        old.message("m2", "still waiting to send", status = "queued")
        old.message("m3", "", kind = "photo")
        old.db.insert("attachments", null, ContentValues().apply {
            put("uid", "m3"); put("kind", "photo"); put("width", 4); put("height", 3); put("data", byteArrayOf(1, 2, 3, 4))
        })
        old.setMeta("pet_memory", "{\"days\":40}")
        old.setMeta("contact_name", "Kiwi")
        old.setMeta("sos_sms_number", "+911234567890")
        val file = backupOf(old)
        old.close()

        // Nothing readable in it.
        val bytes = String(file, Charsets.ISO_8859_1)
        for (secret in listOf("hello from the old phone", "Kiwi", "pet_memory", "SQLite format")) assertFalse(secret, secret in bytes)

        val fresh = store("new")
        val restored = Backup.restore(fresh, ByteArrayInputStream(file), dir, "a long test passphrase", "739148")
        assertNotNull(restored)
        assertEquals(3, restored!!.messages)
        assertEquals(1, restored.media)
        assertEquals(listOf("hello from the old phone", "still waiting to send", ""), fresh.texts())
        assertEquals("{\"days\":40}", fresh.meta("pet_memory"))
        assertEquals("Kiwi", fresh.meta("contact_name"))
        // Settings of the old phone stay there.
        assertNull(fresh.meta("sos_sms_number"))
        // A message that never left the old phone is history now, not something to send.
        assertNull(fresh.db.rawQuery("SELECT status FROM messages WHERE uid = 'm2'", arrayOf<String>()).use { it.moveToFirst(); it.getString(0) })

        // Restoring again adds nothing twice.
        val again = Backup.restore(fresh, ByteArrayInputStream(file), dir, "a long test passphrase", "739148")
        assertEquals(Backup.Restored(0, 0), again)
        fresh.close()
    }

    @Test
    fun aDamagedFileAddsNothingAtAll() {
        val old = store("old")
        repeat(400) { old.message("m$it", "message number $it, long enough to fill a good many pages of the file") }
        val file = backupOf(old)
        old.close()
        val broken = listOf(20, file.size / 2, file.size - 100).map { at -> file.copyOf().also { it[at] = (it[at] + 1).toByte() } }
        for ((i, bytes) in (broken + file.copyOf(file.size * 2 / 3)).withIndex()) {
            val fresh = store("new$i")
            assertNull("$i", runCatching { Backup.restore(fresh, ByteArrayInputStream(bytes), dir, "a long test passphrase", "739148") }.getOrNull())
            assertEquals("$i", emptyList<String>(), fresh.texts())
            fresh.close()
        }
    }

    @Test
    fun theWrongPassphraseOrCodeOpensNothing() {
        val old = store("old")
        old.message("m1", "private")
        val file = backupOf(old)
        old.close()
        val fresh = store("new")
        assertNull(Backup.restore(fresh, ByteArrayInputStream(file), dir, "a long test passphrasE", "739148"))
        assertNull(Backup.restore(fresh, ByteArrayInputStream(file), dir, "a long test passphrase", "739149"))
        assertNull(Backup.restore(fresh, ByteArrayInputStream(file.copyOf(10)), dir, "a long test passphrase", "739148"))
        assertEquals(emptyList<String>(), fresh.texts())
        fresh.close()
    }
}
