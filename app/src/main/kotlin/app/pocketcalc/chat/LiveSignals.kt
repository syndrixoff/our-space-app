package app.pocketcalc.chat

import android.content.Context

/**
 * Whether "online", "typing…" and seen ticks are shared with the partner. Reciprocal, as in most
 * messengers: switched off, you stop sharing yours and stop seeing theirs.
 */
object LiveSignals {
    private const val PREFS = "settings"
    private const val KEY = "lv"

    fun enabled(context: Context): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, true)

    fun set(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
    }
}
