package app.pocketcalc.mind

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * When Mochi goes through the chat (Mind.read): once each time the app is opened, and when its owner asks in Settings. Only
 * while the app is on the screen (Remembering), never in the background.
 */
object Indexing {
    private val _wanted = MutableStateFlow(false)

    /** There may be messages she hasn't read, and it is allowed to look now. */
    val wanted: StateFlow<Boolean> = _wanted

    fun ask() { _wanted.value = true }

    /** Everything has been read, or the app was locked: nothing more until [ask]. */
    fun done() { _wanted.value = false }
}
