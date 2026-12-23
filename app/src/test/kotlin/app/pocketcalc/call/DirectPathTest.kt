package app.pocketcalc.call

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectPathTest {
    private val key = ByteArray(32) { it.toByte() }
    private val loopback = InetAddress.getByName("127.0.0.1")

    @Test
    fun bothEndsFindEachOtherAndAudioGoesStraight() {
        val caller = DirectPath(key, caller = true)
        val callee = DirectPath(key, caller = false)
        val heardByCallee = CopyOnWriteArrayList<ByteArray>()
        val heardByCaller = CopyOnWriteArrayList<ByteArray>()
        try {
            thread(isDaemon = true) { caller.receive { type, body -> if (type == 1.toByte()) heardByCaller += body } }
            thread(isDaemon = true) { callee.receive { type, body -> if (type == 1.toByte()) heardByCallee += body } }
            // Each learns the other's address over the Tor stream; then both probe at once.
            val a = thread(isDaemon = true) { caller.punch(listOf(InetSocketAddress(loopback, callee.port)), 3_000) }
            val b = thread(isDaemon = true) { callee.punch(listOf(InetSocketAddress(loopback, caller.port)), 3_000) }
            a.join(4_000)
            b.join(4_000)
            assertEquals(callee.port, caller.peer?.port)
            assertEquals(caller.port, callee.peer?.port)
            assertTrue(caller.healthy && callee.healthy)

            assertTrue(caller.send(1, byteArrayOf(1, 2, 3)))
            assertTrue(callee.send(1, byteArrayOf(9, 8)))
            val until = System.currentTimeMillis() + 2_000
            while ((heardByCallee.isEmpty() || heardByCaller.isEmpty()) && System.currentTimeMillis() < until) Thread.sleep(10)
            assertArrayEquals(byteArrayOf(1, 2, 3), heardByCallee.single())
            assertArrayEquals(byteArrayOf(9, 8), heardByCaller.single())
        } finally {
            caller.close()
            callee.close()
        }
    }

    @Test
    fun forgedOrReplayedDatagramsAreDropped() {
        val callee = DirectPath(key, caller = false)
        val other = DirectPath(ByteArray(32) { 7 }, caller = true)  // a different key: someone else
        val heard = CopyOnWriteArrayList<ByteArray>()
        val sniffer = DatagramSocket(0)
        try {
            thread(isDaemon = true) { callee.receive { _, body -> heard += body } }
            // Wrong key: never accepted, never becomes the peer.
            thread(isDaemon = true) { other.punch(listOf(InetSocketAddress(loopback, callee.port)), 500) }.join(1_000)
            assertNull(callee.peer)
            // Right key, captured and sent again: the copy is older than the newest seen, so it's dropped.
            val caller = DirectPath(key, caller = true)
            try {
                thread(isDaemon = true) { caller.receive { _, _ -> } }
                thread(isDaemon = true) { caller.punch(listOf(InetSocketAddress(loopback, callee.port)), 2_000) }.join(2_500)
                // Point the caller at the sniffer to capture one real datagram, then replay it to the callee.
                val captured = DatagramPacket(ByteArray(2048), 2048)
                val probe = DirectPath(key, caller = true)
                thread(isDaemon = true) { probe.punch(listOf(InetSocketAddress(loopback, sniffer.localPort)), 300) }
                sniffer.soTimeout = 2_000
                sniffer.receive(captured)
                probe.close()
                caller.send(1, byteArrayOf(42))
                Thread.sleep(200)
                val before = heard.size
                sniffer.send(DatagramPacket(captured.data, captured.length, InetSocketAddress(loopback, callee.port)))
                Thread.sleep(200)
                assertEquals("a replayed old datagram is dropped", before, heard.size)
            } finally {
                caller.close()
            }
        } finally {
            callee.close()
            other.close()
            sniffer.close()
        }
    }

    @Test
    fun addressesTravelAsLiteralsOnly() {
        val sent = listOf(InetSocketAddress(InetAddress.getByName("2401:4900:cb50:d2c9::12"), 40001), InetSocketAddress(loopback, 5))
        val back = DirectPath.decode(DirectPath.encode(sent))
        assertEquals(sent, back)
        // Names that would need a DNS lookup are refused, as is anything malformed.
        assertTrue(DirectPath.decode("example.com 443\nabc 1\n1.2.3 4\nnot an address".encodeToByteArray()).isEmpty())
    }
}
