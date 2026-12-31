package app.pocketcalc.call

/** How this call's route stands with the two of you. */
enum class RouteState {
    /** Nothing to ask: you both chose the same, or they haven't said (an older version of the app). */
    SETTLED,
    /** Your calls use Tor and theirs go direct: you may go direct for this call. */
    ASKED,
    /** You said no. You can still change your mind. */
    STAYED,
    /** Your calls go direct and theirs use Tor: it's up to them. */
    WAITING,
    /** They're staying on Tor. */
    REFUSED,
    /** You both agreed: the phones look for each other. */
    DIRECT,
}

/**
 * Settling whether a call may leave Tor. Each phone says what its owner chose; it goes direct only if both chose that, or
 * the one on Tor agrees during the call. No answer means Tor. [open] runs once, and only then: until it does, this
 * phone's address isn't even looked up, let alone sent.
 */
class RouteDeal(
    private val direct: Boolean,
    private val send: (ByteArray) -> Unit,
    private val changed: (RouteState) -> Unit,
    private val open: () -> Unit,
) {
    private var state = RouteState.SETTLED

    @Synchronized
    fun start() = send(byteArrayOf(if (direct) GO else TOR))

    /** Your answer to going direct, or a change of mind after a no. */
    @Synchronized
    fun answer(yes: Boolean) {
        if (state != RouteState.ASKED && state != RouteState.STAYED) return
        send(byteArrayOf(if (yes) GO else STAY))
        if (yes) agreed() else become(RouteState.STAYED)
    }

    @Synchronized
    fun received(body: ByteArray) {
        if (body.size != 1 || state == RouteState.DIRECT) return
        when (body[0]) {
            GO -> if (direct) agreed() else if (state == RouteState.SETTLED) become(RouteState.ASKED)
            TOR -> if (direct) become(RouteState.WAITING)
            STAY -> if (direct) become(RouteState.REFUSED)
        }
    }

    /** They sent their addresses. An older version sends them without a word, and only when it's set to direct. */
    fun addressesCame() = received(byteArrayOf(GO))

    private fun agreed() {
        become(RouteState.DIRECT)
        open()
    }

    private fun become(next: RouteState) {
        state = next
        changed(next)
    }

    private companion object {
        const val TOR: Byte = 0
        const val GO: Byte = 1
        const val STAY: Byte = 2
    }
}
