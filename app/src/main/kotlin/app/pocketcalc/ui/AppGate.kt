package app.pocketcalc.ui

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * What screens inside the app may ask of the activity that guards it.
 *
 * [checkCode] checks a code against the one typed on the cover; wrong ones count with the cover's, and too many lock
 * the app fully. [beforePicker] and [afterPicker] go around a system screen (a picker, "Save as", a delete prompt):
 * leaving for one doesn't lock the app, as leaving it otherwise does. [passphraseTried] hears about every try at the
 * unlock screen (PeekAlert).
 */
class AppGate(
    val checkCode: suspend (String) -> Boolean,
    val beforePicker: () -> Unit,
    val afterPicker: () -> Unit,
    val passphraseTried: (right: Boolean) -> Unit,
)

/** Null where no one provides it (previews, tests): then nothing that needs it is offered. */
val LocalAppGate = staticCompositionLocalOf<AppGate?> { null }
