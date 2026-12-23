package app.pocketcalc.call

import app.pocketcalc.transport.TorTransport
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

/**
 * One live call over a Tor stream between the two onion services. Every frame is also sealed with
 * AES-GCM under the call's own key, which only travelled inside Signal: Tor alone already encrypts
 * end to end, this makes the call as private as the chat even if the Tor layer were ever broken.
 * The nonce is the direction plus a counter, so frames can't be replayed, reordered or reflected.
 */
class CallSession(
    private val stream: TorTransport.Stream,
    key: ByteArray,
    caller: Boolean,
    private val onRtt: (Int) -> Unit,
) {
    private val key = SecretKeySpec(key.copyOf(), "AES")
    private val sendDirection = if (caller) 1 else 2
    private val receiveDirection = if (caller) 2 else 1
    private var sent = 0L
    private var received = 0L
    private val output = DataOutputStream(BufferedOutputStream(stream.output, 2048))
    private val input = DataInputStream(stream.input)
    private val audio = CallAudio(::queueAudio)
    @Volatile private var closed = false

    // A Tor cell carries ~500 bytes but a 20 ms voice packet is ~40: one cell per packet would waste most of
    // every cell and flood the circuit until audio piles up in Tor's queues (seconds of delay). Packets
    // travel in small bundles instead, and bigger bundles when the round trip says the line is struggling.
    private val bundle = ArrayList<ByteArray>(MAX_BUNDLE)
    @Volatile private var perBundle = BUNDLE
    @Volatile private var dropNext = 0

    var muted: Boolean
        get() = audio.muted
        set(value) {
            audio.muted = value
        }

    /** Runs the call on this thread until either side hangs up or the connection drops. */
    fun run() {
        stream.socket.soTimeout = SILENCE_TIMEOUT_MS
        stream.socket.tcpNoDelay = true
        // A small buffer to Tor: when the line can't keep up, sending blocks (and we skip audio) instead of
        // seconds of speech queueing up.
        runCatching { stream.socket.sendBufferSize = SEND_BUFFER }
        audio.start()
        thread(name = "call-ping", isDaemon = true) {
            while (!closed) {
                send(PING, ByteBuffer.allocate(8).putLong(System.nanoTime()).array())
                Thread.sleep(PING_MS)
            }
        }
        try {
            while (!closed) {
                val (type, body) = receive()
                when (type) {
                    AUDIO -> unbundle(body)
                    PING -> send(PONG, body)
                    PONG -> if (body.size == 8) {
                        val rtt = ((System.nanoTime() - ByteBuffer.wrap(body).long) / 1_000_000).toInt()
                        perBundle = if (rtt > SLOW_RTT_MS) MAX_BUNDLE else BUNDLE
                        onRtt(rtt)
                    }
                    BYE -> break
                }
            }
        } catch (dropped: Exception) {
            // The other side hung up, the connection dropped, or a frame failed to authenticate.
        } finally {
            close()
        }
    }

    fun close() {
        if (closed) return
        runCatching { send(BYE, ByteArray(0)) }
        closed = true
        audio.stop()
        runCatching { stream.socket.close() }
    }

    private fun queueAudio(packet: ByteArray) {
        val ready = synchronized(bundle) {
            bundle += packet
            if (bundle.size < perBundle) return
            bundle.toList().also { bundle.clear() }
        }
        // The last send stalled: the line is backed up, so this bundle is skipped to let it drain.
        if (dropNext > 0) {
            dropNext--
            return
        }
        val body = java.io.ByteArrayOutputStream()
        body.write(ready.size)
        for (p in ready) {
            body.write(p.size shr 8)
            body.write(p.size and 0xFF)
            body.write(p)
        }
        val started = System.nanoTime()
        send(AUDIO, body.toByteArray())
        if ((System.nanoTime() - started) / 1_000_000 > STALL_MS) dropNext = 2
    }

    private fun unbundle(body: ByteArray) {
        if (body.isEmpty()) return
        var at = 1
        repeat(body[0].toInt() and 0xFF) {
            if (at + 2 > body.size) return
            val size = ((body[at].toInt() and 0xFF) shl 8) or (body[at + 1].toInt() and 0xFF)
            at += 2
            if (at + size > body.size) return
            audio.play(body.copyOfRange(at, at + size))
            at += size
        }
    }

    @Synchronized
    private fun send(type: Byte, body: ByteArray) {
        if (closed) return
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce(sendDirection, sent++)))
            }
            val sealed = cipher.doFinal(byteArrayOf(type) + body)
            output.writeShort(sealed.size)
            output.write(sealed)
            output.flush()
        } catch (dropped: Exception) {
            closed = true
        }
    }

    private fun receive(): Pair<Byte, ByteArray> {
        val size = input.readUnsignedShort()
        require(size in 17..MAX_FRAME) { "bad frame" }
        val sealed = ByteArray(size).also { input.readFully(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonce(receiveDirection, received++)))
        }
        val plain = cipher.doFinal(sealed)
        return plain[0] to plain.copyOfRange(1, plain.size)
    }

    private fun nonce(direction: Int, counter: Long): ByteArray = ByteBuffer.allocate(12).putInt(direction).putLong(counter).array()

    private companion object {
        const val AUDIO: Byte = 1
        const val PING: Byte = 2
        const val PONG: Byte = 3
        const val BYE: Byte = 4
        const val MAX_FRAME = 4096
        const val PING_MS = 1_000L
        // Pings flow every second; 10 s of nothing means the other phone is gone.
        const val SILENCE_TIMEOUT_MS = 10_000
        // 3 packets (60 ms) per frame normally, 4 when the round trip passes 1.5 s.
        const val BUNDLE = 3
        const val MAX_BUNDLE = 4
        const val SLOW_RTT_MS = 1_500
        const val STALL_MS = 150
        const val SEND_BUFFER = 8 * 1024
    }
}
