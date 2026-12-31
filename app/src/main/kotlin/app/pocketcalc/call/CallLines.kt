package app.pocketcalc.call

import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * The lines a call could run over, on the phone that answers it. Over Tor one phone may reach the other while the way back
 * doesn't work, so both try: the caller opens a line while it rings ([theirs]), and the phone that answers opens one too
 * ([ours]). The caller's is used if [claim] says it still works, for it is there already.
 */
internal class CallLines<S : Closeable>(private val claim: (S) -> Boolean) {
    private class Line<S>(val stream: S?, val theirs: Boolean)

    private val waiting = LinkedBlockingQueue<Line<S>>()
    private var over = false

    /** The caller's line has come. False, and closed, if the call has its line already or is over. */
    fun theirs(stream: S): Boolean = add(Line(stream, true))

    /** Our own line, or null if it couldn't be opened: theirs may still come. */
    fun ours(stream: S?) {
        add(Line(stream, false))
    }

    /** The first line that works, or null when none came in [ms] or the call ended. */
    fun first(ms: Long): S? {
        val until = System.nanoTime() + ms * 1_000_000
        while (true) {
            val line = waiting.poll(until - System.nanoTime(), TimeUnit.NANOSECONDS) ?: break
            val stream = line.stream ?: if (isOver()) return null else continue
            if (!line.theirs || claim(stream)) {
                end()
                return stream
            }
            runCatching { stream.close() }
        }
        end()
        return null
    }

    /** No more lines: those not used are closed. */
    @Synchronized
    fun end() {
        over = true
        while (true) (waiting.poll() ?: break).stream?.let { runCatching { it.close() } }
        // Whoever waits in [first] stops.
        waiting.add(Line(null, false))
    }

    @Synchronized
    private fun isOver() = over

    @Synchronized
    private fun add(line: Line<S>): Boolean {
        if (over) line.stream?.let { runCatching { it.close() } } else waiting.add(line)
        return !over
    }

    companion object {
        private const val USE = 0x47
        private const val YES = 0x59

        /** On the phone that answers: says it wants this line, and hears whether the caller is still there on it. */
        fun ask(input: InputStream, output: OutputStream): Boolean = runCatching {
            output.write(USE)
            output.flush()
            input.read() == YES
        }.getOrDefault(false)

        /** On the caller's phone: waits until the other phone wants this line. False if it was closed instead. */
        fun wanted(input: InputStream): Boolean = runCatching { input.read() == USE }.getOrDefault(false)

        fun agree(output: OutputStream) {
            output.write(YES)
            output.flush()
        }
    }
}
