package app.pocketcalc.transport

import java.io.IOException
import java.io.InputStream

/**
 * A stream that must deliver by a certain moment. A socket's own timeout starts again with every byte, so a stranger
 * sending one now and then could hold a connection for good, and with a few of them keep the partner's messages out.
 */
internal class TimedInput(
    private val from: InputStream,
    /** Sets how long the socket's next read may wait. */
    private val waitAtMost: (Int) -> Unit,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) : InputStream() {
    private var until: Long? = null

    /** Everything read from now on must have come within [ms]; null lifts the limit and leaves the socket's timeout alone. */
    fun within(ms: Int?) {
        until = ms?.let { now() + it }
    }

    private fun allow() {
        val left = (until ?: return) - now()
        if (left <= 0) throw IOException("too slow")
        waitAtMost(left.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    }

    override fun read(): Int {
        allow()
        return from.read()
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        allow()
        return from.read(b, off, len)
    }

    override fun available(): Int = from.available()
}
