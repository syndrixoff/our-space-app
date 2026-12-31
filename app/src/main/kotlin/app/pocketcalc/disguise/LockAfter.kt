package app.pocketcalc.disguise

import android.content.Context

/**
 * How long the app stays open once the screen goes off. Leaving the app for
 * another one always locks it at once, whatever is chosen: that's when someone else is most likely to be looking.
 */
enum class LockAfter(val label: String, val millis: Long) {
    AT_ONCE("At once", 0),
    MINUTE("1 min", 60_000),
    FIVE("5 min", 300_000);

    /** Whether being away since [left] (or 0: not away) is too long at [now], both by the clock that runs on in sleep. */
    fun over(left: Long, now: Long): Boolean = left != 0L && now - left >= millis

    companion object {
        private const val PREFS = "settings"
        private const val AFTER = "la"

        fun of(context: Context): LockAfter = entries.getOrElse(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(AFTER, 0)) { AT_ONCE }

        fun set(context: Context, choice: LockAfter) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(AFTER, choice.ordinal).apply()
    }
}
