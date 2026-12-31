package app.pocketcalc.call

import org.junit.Assert.assertEquals
import org.junit.Test

class RouteDealTest {
    /** Two phones; what one says reaches the other when [deliver] runs. */
    private class Two(aDirect: Boolean, bDirect: Boolean) {
        val toA = ArrayDeque<ByteArray>()
        val toB = ArrayDeque<ByteArray>()
        var a = RouteState.SETTLED
        var b = RouteState.SETTLED
        var openedA = 0
        var openedB = 0
        val phoneA = RouteDeal(aDirect, { toB += it }, { a = it }) { openedA++ }
        val phoneB = RouteDeal(bDirect, { toA += it }, { b = it }) { openedB++ }
        fun start() { phoneA.start(); phoneB.start(); deliver() }
        fun deliver() {
            while (toA.isNotEmpty() || toB.isNotEmpty()) {
                toB.removeFirstOrNull()?.let(phoneB::received)
                toA.removeFirstOrNull()?.let(phoneA::received)
            }
        }
        val opened get() = openedA to openedB
    }

    @Test
    fun goesDirectAtOnceOnlyWhenBothChoseIt() {
        Two(aDirect = true, bDirect = true).run { start(); assertEquals(1 to 1, opened) }
        Two(aDirect = false, bDirect = false).run { start(); assertEquals(0 to 0, opened); assertEquals(RouteState.SETTLED to RouteState.SETTLED, a to b) }
        Two(aDirect = true, bDirect = false).run { start(); assertEquals(0 to 0, opened); assertEquals(RouteState.WAITING to RouteState.ASKED, a to b) }
        Two(aDirect = false, bDirect = true).run { start(); assertEquals(0 to 0, opened); assertEquals(RouteState.ASKED to RouteState.WAITING, a to b) }
    }

    @Test
    fun theOneOnTorDecides() = Two(aDirect = true, bDirect = false).run {
        start()
        phoneA.answer(true); deliver()
        assertEquals("the one who isn't asked can't answer", 0 to 0, opened)
        phoneB.answer(false); deliver()
        assertEquals(0 to 0, opened)
        assertEquals(RouteState.REFUSED to RouteState.STAYED, a to b)
        phoneB.answer(true); deliver()
        assertEquals("a change of mind", 1 to 1, opened)
        phoneB.answer(true); phoneA.received(byteArrayOf(1)); deliver()
        assertEquals("only once", 1 to 1, opened)
    }

    @Test
    fun theirAddressesAloneNeverOpenThisPhone() {
        var opened = 0
        var state = RouteState.SETTLED
        val onTor = RouteDeal(false, {}, { state = it }) { opened++ }
        onTor.start(); onTor.addressesCame(); onTor.addressesCame()
        assertEquals(0, opened)
        assertEquals(RouteState.ASKED, state)
        // An older version that is set to direct sends only its addresses.
        val direct = RouteDeal(true, {}, {}) { opened++ }
        direct.start(); direct.addressesCame()
        assertEquals(1, opened)
    }
}
