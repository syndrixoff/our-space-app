package app.pocketcalc.chat

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** How the chat behaves on this phone. All off until switched on. */
object ChatOptions {
    // Beside the app's other small settings, under names that say nothing.
    private const val PREFS = "settings"

    /** Enter sends; off, it starts a new line. */
    var enterSends by mutableStateOf(false)
        private set

    /** After a voice message, the next one plays by itself. */
    var playsOn by mutableStateOf(false)
        private set

    /** A small sound for a message that comes while the chat is open. */
    var chimes by mutableStateOf(false)
        private set

    /** Links you send carry the page's title ([LinkPreview]). */
    var previews by mutableStateOf(false)
        private set

    fun load(context: Context) {
        val prefs = prefs(context)
        enterSends = prefs.getBoolean("en", false)
        playsOn = prefs.getBoolean("rw", false)
        chimes = prefs.getBoolean("sd", false)
        previews = prefs.getBoolean("lp", false)
    }

    fun setEnterSends(context: Context, on: Boolean) { enterSends = on; keep(context, "en", on) }
    fun setPlaysOn(context: Context, on: Boolean) { playsOn = on; keep(context, "rw", on) }
    fun setChimes(context: Context, on: Boolean) { chimes = on; keep(context, "sd", on) }
    fun setPreviews(context: Context, on: Boolean) { previews = on; keep(context, "lp", on) }

    private fun keep(context: Context, key: String, on: Boolean) = prefs(context).edit().putBoolean(key, on).apply()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
