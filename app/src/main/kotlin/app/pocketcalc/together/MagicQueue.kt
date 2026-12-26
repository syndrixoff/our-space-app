package app.pocketcalc.together

/**
 * Moments waiting their turn: one plays at a time, in the order the messages came, and none cuts another off. The
 * same one twice in a row plays once ("haha" "hahaha"), and at most [MOST] wait, so a burst of messages doesn't turn
 * into a minute of fireworks. No Android here.
 */
class MagicQueue {
    private val waiting = ArrayDeque<WordMagic>()
    var playing: WordMagic? = null
        private set

    /** Adds [magic]; true if nothing was playing, so it plays now ([playing]). */
    fun add(magic: WordMagic): Boolean {
        if (playing == null) {
            playing = magic
            return true
        }
        if ((waiting.lastOrNull() ?: playing) != magic && waiting.size < MOST) waiting.addLast(magic)
        return false
    }

    /** The one playing is done: the next one, or null. */
    fun next(): WordMagic? {
        playing = waiting.removeFirstOrNull()
        return playing
    }

    companion object {
        const val MOST = 3
    }
}
