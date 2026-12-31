package app.pocketcalc.call

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingDealTest {
    /** Two phones; what one says reaches the other when [deliver] runs. */
    private class Pair {
        val toA = ArrayDeque<ByteArray>()
        val toB = ArrayDeque<ByteArray>()
        val seenA = ArrayList<kotlin.Pair<RecordingState, String?>>()
        val seenB = ArrayList<kotlin.Pair<RecordingState, String?>>()
        val a = RecordingDeal({ toB += it }) { s, id -> seenA += s to id }
        val b = RecordingDeal({ toA += it }) { s, id -> seenB += s to id }
        fun deliver() {
            while (toA.isNotEmpty() || toB.isNotEmpty()) {
                toB.removeFirstOrNull()?.let(b::received)
                toA.removeFirstOrNull()?.let(a::received)
            }
        }
        val states get() = (seenA.lastOrNull()?.first ?: RecordingState.NONE) to (seenB.lastOrNull()?.first ?: RecordingState.NONE)
    }

    @Test
    fun recordsOnlyAfterBothAgree() = Pair().run {
        a.ask(); deliver()
        assertEquals(RecordingState.ASKING to RecordingState.ASKED, states)
        b.answer(true); deliver()
        assertEquals(RecordingState.ON to RecordingState.ON, states)
        assertEquals(seenA.last().second, seenB.last().second)
    }

    @Test
    fun aNoAndAWithdrawnQuestionRecordNothing() = Pair().run {
        a.ask(); deliver(); b.answer(false); deliver()
        assertEquals(RecordingState.NONE to RecordingState.NONE, states)
        a.ask(); deliver(); a.stop(); deliver(); b.answer(true); deliver()
        assertTrue((seenA + seenB).none { it.first == RecordingState.ON })
    }

    @Test
    fun eitherStopsItForBoth() = Pair().run {
        a.ask(); deliver(); b.answer(true); deliver(); b.stop(); deliver()
        assertEquals(RecordingState.NONE to RecordingState.NONE, states)
    }

    @Test
    fun askingAtTheSameMomentIsTwoYeses() = Pair().run {
        a.ask(); b.ask(); deliver()
        assertEquals(RecordingState.ON to RecordingState.ON, states)
        assertEquals(seenA.last().second, seenB.last().second)
    }

    @Test
    fun aYesCrossingAWithdrawalEndsOnBothPhones() = Pair().run {
        a.ask(); toB.removeFirst().let(b::received)
        a.stop(); b.answer(true); deliver()
        assertEquals(RecordingState.NONE to RecordingState.NONE, states)
        assertTrue(seenA.none { it.first == RecordingState.ON })
    }

    @Test
    fun anUnaskedYesOrNonsenseNeverStartsIt() {
        val seen = ArrayList<RecordingState>()
        val deal = RecordingDeal({}) { s, _ -> seen += s }
        deal.received(ByteArray(17).also { it[0] = 2 })
        deal.received(ByteArray(3))
        deal.received(ByteArray(0))
        assertTrue(seen.isEmpty())
    }

    @Test
    fun aSilentMicrophoneLeavesNoHole() {
        var now = 0L
        val track = OwnTrack("x") { now }
        track.add(byteArrayOf(0x4B, 2, 3))
        now = 10_000
        track.add(byteArrayOf(0x4B, 5, 6))
        val (bytes, ms) = track.take()
        assertEquals(10_020L, ms)
        val packets = CallPlayer.packets(bytes)
        assertEquals(501, packets.size)
        assertArrayEquals(byteArrayOf(0x48), packets[250])
    }

    @Test
    fun ownTrackIsPacketsLikeAVoiceMessage() {
        val track = OwnTrack("x") { 0 }
        track.add(byteArrayOf(1, 2, 3)); track.add(byteArrayOf(4))
        val (bytes, ms) = track.take()
        assertEquals(40L, ms)
        val packets = CallPlayer.packets(bytes)
        assertEquals(2, packets.size)
        assertArrayEquals(byteArrayOf(1, 2, 3), packets[0])
        assertArrayEquals(bytes, CallPlayer.join(packets))
        assertArrayEquals(shortArrayOf(32767, 5, 7), CallPlayer.mix(listOf(shortArrayOf(30000, 2), shortArrayOf(30000, 3, 7))))
    }
}
