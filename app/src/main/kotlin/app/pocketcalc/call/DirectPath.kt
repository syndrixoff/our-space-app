package app.pocketcalc.call

import java.io.Closeable
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * A call's direct path: UDP straight between the two phones, about 0.1 s each way instead of Tor's 0.5-2 s. It's
 * found through the call's Tor stream, which carries each phone's addresses inside the call's encryption. Both phones
 * then send sealed probes to each other's addresses at the same time, which opens their firewalls (mobile IPv6 allows
 * this; two IPv4 phones behind their carriers' NAT usually can't, and the call stays on Tor). Only the partner learns
 * this phone's address.
 *
 * Every datagram carries its counter and is sealed with the call key (AES-GCM) in its own nonce space (directions 3
 * and 4; the Tor stream uses 1 and 2), and is dropped unless it authenticates and is newer than the newest seen.
 */
class DirectPath(key: ByteArray, caller: Boolean, port: Int = 0) : Closeable {
    private val key = SecretKeySpec(key.copyOf(), "AES")
    private val socket = DatagramSocket(null).apply { bind(InetSocketAddress(port)) }
    private val sendDirection = if (caller) 3 else 4
    private val receiveDirection = if (caller) 4 else 3
    private val sendLock = Any()
    private var sent = 0L
    private var newest = -1L
    @Volatile private var closed = false

    /** The partner's address that answered; null until one has. */
    @Volatile var peer: InetSocketAddress? = null
        private set

    /** When the partner was last heard on this path (System.nanoTime). */
    @Volatile var lastHeard = 0L
        private set

    val port: Int get() = socket.localPort

    /** Whether audio should go this way now: a peer that was heard in the last [HEALTHY_MS]. */
    val healthy: Boolean get() = peer != null && System.nanoTime() - lastHeard < HEALTHY_MS * 1_000_000L

    /** This phone's addresses the partner might reach: public IPv6, and Wi-Fi (LAN) addresses. */
    fun candidates(): List<InetSocketAddress> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress && !it.isAnyLocalAddress && !it.isMulticastAddress }
            .map { InetSocketAddress(it, port) }
    }.getOrDefault(emptyList())

    /**
     * Probes [theirs] every 100 ms until one answers or [ms] passes; true once a direct path is up. Blocks: call on its
     * own thread while [receive] runs on another.
     */
    fun punch(theirs: List<InetSocketAddress>, ms: Long): Boolean {
        val deadline = System.nanoTime() + ms * 1_000_000L
        while (!closed && peer == null && System.nanoTime() < deadline) {
            for (address in theirs) send(address, PROBE, EMPTY)
            Thread.sleep(100)
        }
        return peer != null
    }

    /** Sends to the partner over this path; false if there's no path yet. */
    fun send(type: Byte, body: ByteArray): Boolean {
        val to = peer ?: return false
        send(to, type, body)
        return true
    }

    private fun send(to: InetSocketAddress, type: Byte, body: ByteArray) {
        if (closed) return
        val bytes = synchronized(sendLock) {
            val counter = sent++
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce(sendDirection, counter)))
            }
            ByteBuffer.allocate(8).putLong(counter).array() + cipher.doFinal(byteArrayOf(type) + body)
        }
        runCatching { socket.send(DatagramPacket(bytes, bytes.size, to)) }
    }

    /**
     * Receives until closed: answers probes, settles on the first address that answers, and hands every other packet
     * to [onPacket] (type, body). Blocks: call on its own thread.
     */
    fun receive(onPacket: (Byte, ByteArray) -> Unit) {
        val buffer = ByteArray(MAX_DATAGRAM)
        val packet = DatagramPacket(buffer, buffer.size)
        while (!closed) {
            try {
                packet.setData(buffer, 0, buffer.size)
                socket.receive(packet)
            } catch (stopped: IOException) {
                if (closed) return else continue
            }
            val opened = open(packet.data, packet.offset, packet.length) ?: continue
            val from = packet.socketAddress as? InetSocketAddress ?: continue
            lastHeard = System.nanoTime()
            // Their packet reached us, and our answer goes back through the hole it opened: that address works.
            if (peer == null) peer = from
            when (opened.first) {
                PROBE -> send(from, PROBE_ACK, EMPTY)
                PROBE_ACK -> Unit
                else -> onPacket(opened.first, opened.second)
            }
        }
    }

    /** Type and body of a datagram, or null if it doesn't authenticate or isn't newer than the newest seen. */
    private fun open(data: ByteArray, offset: Int, length: Int): Pair<Byte, ByteArray>? {
        if (length < 8 + 17) return null
        val counter = ByteBuffer.wrap(data, offset, 8).long
        if (counter <= newest) return null
        val plain = runCatching {
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonce(receiveDirection, counter)))
            }.doFinal(data, offset + 8, length - 8)
        }.getOrNull() ?: return null
        newest = counter
        return plain[0] to plain.copyOfRange(1, plain.size)
    }

    override fun close() {
        closed = true
        socket.close()
    }

    companion object {
        const val PROBE: Byte = 10
        const val PROBE_ACK: Byte = 11
        /** Not heard for this long, audio goes back over Tor. */
        const val HEALTHY_MS = 1_500L
        private const val MAX_DATAGRAM = 2048
        private val EMPTY = ByteArray(0)

        private fun nonce(direction: Int, counter: Long): ByteArray = ByteBuffer.allocate(12).putInt(direction).putLong(counter).array()

        /** Addresses as text for the Tor stream: one "address port" per line. */
        fun encode(addresses: List<InetSocketAddress>): ByteArray =
            addresses.joinToString("\n") { "${it.address.hostAddress?.substringBefore('%')} ${it.port}" }.encodeToByteArray()

        fun decode(body: ByteArray): List<InetSocketAddress> = body.decodeToString().lines().mapNotNull { line ->
            val (host, port) = line.split(' ').takeIf { it.size == 2 } ?: return@mapNotNull null
            // Only literal addresses: never a name that would need DNS.
            if (!host.matches(LITERAL)) return@mapNotNull null
            runCatching { InetSocketAddress(InetAddress.getByName(host), port.toInt()) }.getOrNull()
        }.take(16)

        /** A dotted IPv4 address, or an IPv6 one (it has a colon): never anything a resolver would look up. */
        private val LITERAL = Regex("""(\d{1,3}\.){3}\d{1,3}|[0-9a-fA-F.]*:[0-9a-fA-F:.]{1,44}""")
    }
}
