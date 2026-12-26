package app.pocketcalc.data

import android.content.ContentValues
import android.os.Bundle
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pocketcalc.crypto.Crypto
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Finding whose turn it is must stay quick with a pile of photos waiting: it runs before every single item. */
@RunWith(AndroidJUnit4::class)
class QueueSpeedDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun aPileOfPhotosDoesntSlowTheLine() {
        val dir = File(instrumentation.targetContext.noBackupFilesDir, "queue-test").apply { deleteRecursively(); mkdirs() }
        try {
            val store = MessageStore.open(dir, Crypto.random(32))
            val db = store.db
            repeat(60) { i ->
                db.insertOrThrow("outbox", null, ContentValues().apply {
                    put("envelope_id", "e$i")
                    put("message_uid", "m$i")
                    put("ciphertext", Crypto.random(390_000))
                    put("created_at", 1_766_000_000_000L + i)
                })
            }
            fun line(): Double {
                val start = SystemClock.elapsedRealtimeNanos()
                repeat(5) {
                    db.rawQuery("SELECT envelope_id, message_uid, created_at FROM outbox ORDER BY created_at, rowid", arrayOf<String>()).use { while (it.moveToNext()) it.getString(0) }
                }
                return (SystemClock.elapsedRealtimeNanos() - start) / 5e6
            }
            line()
            val with = line()
            db.execSQL("DROP INDEX outbox_line")
            val without = line()
            store.close()
            instrumentation.sendStatus(0, Bundle().apply { putString("stream", "\n60 photos waiting: %.1f ms with the index, %.1f ms without\n".format(with, without)) })
            assertTrue("$with ms", with < 20)
        } finally {
            dir.deleteRecursively()
        }
    }
}
