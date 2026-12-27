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
 *
 * With [direct] allowed, the phones also try a direct path ([DirectPath]): their addresses go over this stream, and if
 * one answers, the audio goes straight between the phones (about 0.1 s instead of Tor's 0.5-2 s), back over Tor
 * whenever the direct path goes quiet. The Tor stream stays open all call long, as the fallback.
 */
class CallSession(
    private val stream: TorTransport.Stream,
    key: ByteArray,
    caller: Boolean,
    direct: Boolean = false,
    private val onPath: (Boolean) -> Unit = {},
    private val onHealth: (CallHealth) -> Unit = {},
    private val onRtt: (Int) -> Unit,
) {
    private val key = SecretKeySpec(key.copyOf(), "AES")
    private val sendDirection = if (caller) 1 else 2
    private val receiveDirection = if (caller) 2 else 1
    private var sent = 0L
    private var received = 0L
    private val output = DataOutputStream(BufferedOutputStream(stream.output, 2048))
    private val input = DataInputStream(stream.input)
    private val audio = CallAudio(::queueAudio, ::onTrouble)
    @Volatile private var closed = false
    private val path: DirectPath? = if (direct) runCatching { DirectPath(key, caller) }.getOrNull() else null
    @Volatile private var wasDirect = false
    private val healthLock = Any()
    private var health = CallHealth()
    // When their voice last arrived (System.nanoTime); from the start, so the first seconds count as fine.
    @Volatile private var heardAt = System.nanoTime()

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
        stream.timeoutMs = SILENCE_TIMEOUT_MS
        // A small buffer to Tor: when the line can't keep up, sending blocks (and we skip audio) instead of
        // seconds of speech queueing up.
        runCatching { stream.sendBuffer(SEND_BUFFER) }
        audio.start()
        thread(name = "call-ping", isDaemon = true) {
            while (!closed) {
                send(PING, ByteBuffer.allocate(8).putLong(System.nanoTime()).array())
                // A muted partner still sends (silent) voice, so nothing at all means the line is stuck.
                val hearing = System.nanoTime() - heardAt < QUIET_MS * 1_000_000L
                updateHealth { it.copy(hearing = hearing) }
                Thread.sleep(PING_MS)
            }
        }
        path?.let { direct ->
            thread(name = "call-direct", isDaemon = true) { direct.receive(::onDirect) }
            // Pings keep the direct path's firewall holes open and say when it's gone quiet.
            thread(name = "call-direct-ping", isDaemon = true) {
                while (!closed) {
                    direct.send(PING, ByteBuffer.allocate(8).putLong(System.nanoTime()).array())
                    val healthy = direct.healthy
                    if (healthy != wasDirect) {
                        wasDirect = healthy
                        onPath(healthy)
                    }
                    Thread.sleep(DIRECT_PING_MS)
                }
            }
            send(CANDIDATES, DirectPath.encode(direct.candidates()))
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
                        if (path?.healthy != true) onRtt(rtt)
                    }
                    // Their addresses: try to reach them directly (a phone without direct calls never sends these).
                    CANDIDATES -> path?.let { direct ->
                        val theirs = DirectPath.decode(body)
                        if (theirs.isNotEmpty()) thread(name = "call-punch", isDaemon = true) {
                            // Firewalls don't always open on the first try: keep trying now and then, all call long.
                            var ms = PUNCH_MS
                            while (!closed && !direct.punch(theirs, ms)) {
                                Thread.sleep(REPUNCH_MS)
                                ms = REPUNCH_BURST_MS
                            }
                        }
                    }
                    // What their phone can't do (an older version never sends this).
                    STATUS -> if (body.size == 1) {
                        val flags = body[0].toInt()
                        updateHealth { it.copy(theirMic = flags and MIC_DOWN == 0, theirSpeaker = flags and SPEAKER_DOWN == 0) }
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
        stream.close()
        path?.close()
    }

    /** This phone's microphone or speaker stopped or came back: shown here, and told to the partner. */
    private fun onTrouble(trouble: CallAudio.Trouble) {
        updateHealth { it.copy(myMic = !trouble.mic, mySpeaker = !trouble.speaker) }
        send(STATUS, byteArrayOf(((if (trouble.mic) MIC_DOWN else 0) or (if (trouble.speaker) SPEAKER_DOWN else 0)).toByte()))
    }

    private fun updateHealth(change: (CallHealth) -> CallHealth) {
        val now = synchronized(healthLock) {
            val next = change(health)
            if (next == health) return
            health = next
            next
        }
        onHealth(now)
    }

    /** A packet on the direct path. */
    private fun onDirect(type: Byte, body: ByteArray) {
        when (type) {
            AUDIO -> {
                heardAt = System.nanoTime()
                audio.play(body)
            }
            PING -> path?.send(PONG, body)
            PONG -> if (body.size == 8) onRtt(((System.nanoTime() - ByteBuffer.wrap(body).long) / 1_000_000).toInt())
        }
    }

    private fun queueAudio(packet: ByteArray) {
        // Direct: each 20 ms packet goes on its own at once, no bundling (a datagram costs little).
        if (path?.healthy == true && path.send(AUDIO, packet)) return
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
        heardAt = System.nanoTime()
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
        /** This phone's direct addresses (Tor stream only). */
        const val CANDIDATES: Byte = 5
        /** What this phone can't do right now: one byte of [MIC_DOWN] and [SPEAKER_DOWN]. */
        const val STATUS: Byte = 6
        const val MIC_DOWN = 1
        const val SPEAKER_DOWN = 2
        /** How long the phones first try to reach each other directly; then a shorter try every [REPUNCH_MS]. */
        const val PUNCH_MS = 8_000L
        const val REPUNCH_MS = 10_000L
        const val REPUNCH_BURST_MS = 2_000L
        /** No voice from them for this long (not even a muted partner's silence): the line is stuck. */
        const val QUIET_MS = 5_000L
        const val DIRECT_PING_MS = 250L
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
