package app.pocketcalc.call

import java.io.Closeable
import java.io.PipedInputStream
import java.io.PipedOutputStream
import kotlin.concurrent.thread
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CallLinesTest {
    private class Line : Closeable {
        @Volatile var closed = false
        override fun close() { closed = true }
    }

    @Test
    fun theCallersLineIsUsedWhenOursCannotBeOpened() {
        val lines = CallLines<Line> { true }
        val theirs = Line()
        lines.ours(null)
        thread { Thread.sleep(50); lines.theirs(theirs) }
        assertSame(theirs, lines.first(5_000))
        assertFalse(theirs.closed)
    }

    @Test
    fun ourLineIsUsedWhenTheirsNoLongerWorks() {
        val lines = CallLines<Line> { false }
        val theirs = Line()
        val ours = Line()
        lines.theirs(theirs)
        lines.ours(ours)
        assertSame(ours, lines.first(5_000))
        assertTrue(theirs.closed)
        assertFalse(ours.closed)
    }

    @Test
    fun aLineThatComesLateIsClosed() {
        val lines = CallLines<Line> { true }
        lines.ours(Line())
        val spare = Line()
        lines.theirs(spare)
        lines.first(1_000)
        val late = Line()
        assertTrue(spare.closed)
        assertFalse(lines.theirs(late))
        assertTrue(late.closed)
    }

    @Test
    fun hangingUpEndsTheWait() {
        val lines = CallLines<Line> { true }
        thread { Thread.sleep(50); lines.end() }
        val began = System.nanoTime()
        assertNull(lines.first(20_000))
        assertTrue(System.nanoTime() - began < 5_000_000_000)
        assertNull(CallLines<Line> { true }.first(20))
    }

    @Test
    fun bothPhonesAgreeOnTheLine() {
        val toCaller = PipedOutputStream()
        val callerHears = PipedInputStream(toCaller)
        val toOther = PipedOutputStream()
        val otherHears = PipedInputStream(toOther)
        var used = false
        val caller = thread { if (CallLines.wanted(callerHears)) { used = true; CallLines.agree(toOther) } }
        assertTrue(CallLines.ask(otherHears, toCaller))
        caller.join()
        assertTrue(used)
        toOther.close()
        assertFalse("the caller hung up", CallLines.ask(otherHears, PipedOutputStream(PipedInputStream())))
    }
}
