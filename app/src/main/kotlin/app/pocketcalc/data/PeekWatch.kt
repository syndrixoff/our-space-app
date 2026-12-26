package app.pocketcalc.data

/**
 * Tells someone trying to get in from you mistyping: true at the [LIMIT]th wrong code or passphrase in a row, all
 * within [WINDOW_MS], and then not again for [QUIET_MS]. A right one clears the count. No Android here.
 */
class PeekWatch {
    private val wrong = ArrayDeque<Long>()
    private var last: Long? = null

    @Synchronized
    fun record(right: Boolean, now: Long): Boolean {
        if (right) {
            wrong.clear()
            return false
        }
        wrong.addLast(now)
        while (wrong.isNotEmpty() && now - wrong.first() > WINDOW_MS) wrong.removeFirst()
        if (wrong.size < LIMIT) return false
        wrong.clear()
        if (last?.let { now - it < QUIET_MS } == true) return false
        last = now
        return true
    }

    companion object {
        const val LIMIT = 3
        const val WINDOW_MS = 10 * 60_000L
        const val QUIET_MS = 10 * 60_000L
    }
}
