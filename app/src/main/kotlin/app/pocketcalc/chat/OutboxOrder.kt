package app.pocketcalc.chat

/**
 * Whose turn it is in the outbox: first in, first out. Only an SOS goes ahead of the line. One the partner's phone
 * answered but wouldn't take (their app is older and can't read it, say) steps behind the others and is tried again
 * later: nothing is dropped, and nothing waits behind it for good. No Android here.
 */
class OutboxOrder {
    private val refusals = HashMap<String, Int>()

    /** [items] oldest first → the order to send them in. */
    fun <T> line(items: List<T>, id: (T) -> String, sos: (T) -> Boolean): List<T> {
        refusals.keys.retainAll(items.mapTo(HashSet(), id))
        return items.sortedWith(compareBy { if (sos(it)) -1 else refusals[id(it)] ?: 0 })
    }

    /** The partner's phone answered, but not with a yes. */
    fun refused(id: String) {
        refusals[id] = (refusals[id] ?: 0) + 1
    }

    companion object {
        /** Refusals in one go before pausing: then it's likely the phones, not the items (a changed identity). */
        const val PAUSE_AFTER = 3
    }
}
