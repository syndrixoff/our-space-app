package app.pocketcalc.disguise

import android.content.Context

/** How long the phone lies flat and still, untouched, before it locks (PutDownLock). A minute unless chosen otherwise. */
enum class PutDownAfter(val label: String, val millis: Long) {
    HALF("30 sec", 30_000),
    MINUTE("1 min", 60_000),
    FIVE("5 min", 300_000);

    companion object {
        private const val PREFS = "settings"
        private const val AFTER = "pda"

        fun of(context: Context): PutDownAfter = entries.getOrElse(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(AFTER, MINUTE.ordinal)) { MINUTE }

        fun set(context: Context, choice: PutDownAfter) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(AFTER, choice.ordinal).apply()
    }
}
