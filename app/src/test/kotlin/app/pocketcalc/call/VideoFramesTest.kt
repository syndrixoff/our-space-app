package app.pocketcalc.call

import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoFramesTest {
    private fun frame(key: Boolean, size: Int) = VideoFrame(key, 480, 640, ByteArray(size) { it.toByte() })

    @Test
    fun picturesComeBackAsTheyWere() {
        val joiner = VideoPieces.Joiner()
        for ((number, size) in listOf(1, 1_094, 1_095, 1_096, 30_000).withIndex()) {
            val pieces = VideoPieces.cut(number, frame(number == 0, size))!!
            assertTrue(pieces.all { it.size <= VideoPieces.PIECE + 6 })
            val seen = pieces.map(joiner::add)
            assertTrue(seen.dropLast(1).all { it == null })
            assertArrayEquals(frame(false, size).data, seen.last()!!.data)
            assertEquals(480 to 640, seen.last()!!.width to seen.last()!!.height)
            assertEquals(number, joiner.last)
        }
        assertNull("too big to send", VideoPieces.cut(9, frame(true, 300_000)))
    }

    @Test
    fun afterALossNothingShowsUntilAPictureThatStandsAlone() {
        val joiner = VideoPieces.Joiner()
        fun add(number: Int, key: Boolean, drop: Int = -1) = VideoPieces.cut(number, frame(key, 3_000))!!.filterIndexed { i, _ -> i != drop }.map(joiner::add).last()
        assertNull("nothing before the first that stands alone", add(0, key = false))
        assertNotNull(add(1, key = true))
        assertNull(add(2, key = false, drop = 1))
        assertTrue(joiner.broken)
        assertNull(add(3, key = false))
        assertNotNull(add(4, key = true))
        assertNotNull(add(5, key = false))
        assertNull("one missing entirely", add(7, key = false))
    }

    @Test
    fun rubbishIsIgnored() {
        val joiner = VideoPieces.Joiner()
        for (bytes in listOf(ByteArray(0), ByteArray(6), ByteArray(7), ByteArray(40) { -1 })) assertNull(joiner.add(bytes))
        val huge = VideoPieces.cut(0, VideoFrame(true, 9_000, 9_000, ByteArray(10)))!!
        assertNull(huge.map(joiner::add).last())
    }

    @Test
    fun overTorOnlyAFewPicturesAreOnTheirWay() {
        val pace = VideoPace()
        var now = 10_000L
        var made = 0
        repeat(100) { if (pace.next(now, direct = false) != null) { pace.sent(now); made++ }; now += 20 }
        assertEquals("nothing came back in two seconds", 3, made)
        pace.arrived(2)
        assertNull("the voice is late", pace.next(now, direct = false, behind = true))
        assertEquals(3, pace.next(now, direct = false))
        // Straight between the phones a picture may get lost: after three seconds it goes on. Over Tor it is only late.
        val stuck = VideoPace()
        repeat(20) { stuck.sent(now) }
        assertNull(stuck.next(now + 2_900, direct = true))
        assertNull(stuck.next(now + 10_000, direct = false))
        assertEquals(20, stuck.next(now + 3_100, direct = true))
    }

    @Test
    fun aLineThatFallsBehindIsNoticedBeforeItsPingsComeBack() {
        val lag = LineLag(1_000)
        assertFalse("nothing known yet", lag.behind(50_000))
        lag.answered(10_000, 11_500)
        assertFalse(lag.behind(12_400))
        lag.answered(11_000, 12_700)
        assertFalse(lag.behind(13_600))
        assertTrue("the next pings are stuck", lag.behind(14_800))
        lag.answered(12_000, 16_000)
        lag.answered(15_000, 16_500)
        assertFalse("caught up", lag.behind(16_600))
    }

    @Test
    fun planesAreCopiedWhateverTheirLayout() {
        // 8 x 4 with rows 10 apart, into bytes 2 apart.
        val from = ByteBuffer.wrap(ByteArray(40) { it.toByte() })
        val to = ByteBuffer.wrap(ByteArray(32))
        copyPlane(Plane(from, 10, 1), 2, 0, 2, Plane(to, 8, 2), 3, 2)
        assertEquals(listOf(2, 4, 6), listOf(0, 2, 4).map { to.get(it).toInt() })
        assertEquals(listOf(22, 24, 26), listOf(8, 10, 12).map { to.get(it).toInt() })
        val straight = ByteBuffer.wrap(ByteArray(8))
        copyPlane(Plane(from, 10, 1), 1, 1, 1, Plane(straight, 4, 1), 4, 2)
        assertEquals(listOf(11, 12, 13, 14, 21, 22, 23, 24), List(8) { straight.get(it).toInt() })
    }
}
