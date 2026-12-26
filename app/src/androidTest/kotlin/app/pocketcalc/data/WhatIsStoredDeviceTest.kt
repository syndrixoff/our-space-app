package app.pocketcalc.data

import android.database.Cursor
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Opens this phone's real vault (a test phone's) and looks through every table and column for words. Give it
 * `-e passphrase "…" -e kept "said in the chat" -e gone "said in disappearing mode"`; skipped without them.
 */
@RunWith(AndroidJUnit4::class)
class WhatIsStoredDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun disappearingWordsAreNowhereInTheDatabase() {
        val arguments = InstrumentationRegistry.getArguments()
        val passphrase = arguments.getString("passphrase")
        assumeTrue(passphrase != null)
        val context = instrumentation.targetContext
        assertTrue("passphrase", Session.unlock(context, passphrase!!.replace('_', ' ')))
        val db = Session.store(context).db
        val tables = db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table'", arrayOf<String>()).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
        var cells = 0
        fun holding(word: String): List<String> = tables.filter { table ->
            db.rawQuery("SELECT * FROM $table", arrayOf<String>()).use { c ->
                var found = false
                while (c.moveToNext()) for (i in 0 until c.columnCount) {
                    cells++
                    val text = when (c.getType(i)) {
                        Cursor.FIELD_TYPE_BLOB -> String(c.getBlob(i), Charsets.ISO_8859_1)
                        Cursor.FIELD_TYPE_NULL -> ""
                        else -> c.getString(i)
                    }
                    if (word in text) found = true
                }
                found
            }
        }
        // The search works: it finds what the chat does keep.
        assertEquals(listOf("messages"), holding(arguments.getString("kept")!!.replace('_', ' ')))
        val gone = holding(arguments.getString("gone")!!.replace('_', ' '))
        instrumentation.sendStatus(0, Bundle().apply { putString("stream", "\nlooked at $cells values in ${tables.size} tables; disappearing words found in: $gone\n") })
        assertEquals(emptyList<String>(), gone)
        Session.lockFully(context)
    }
}
