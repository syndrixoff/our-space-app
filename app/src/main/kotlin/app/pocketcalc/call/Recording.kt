package app.pocketcalc.call

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.UUID

/** Where the two of you are about recording this call. */
enum class RecordingState { NONE, ASKING, ASKED, ON }

/**
 * Agreeing to record a call. Nothing is recorded unless both said yes to the same request; no answer means no (an older
 * version of the app never answers), and either can stop it at any time, on both phones.
 */
class RecordingDeal(private val send: (ByteArray) -> Unit, private val changed: (RecordingState, id: String?) -> Unit) {
    private var state = RecordingState.NONE
    private var id: UUID? = null

    @Synchronized
    fun ask() {
        if (state != RecordingState.NONE) return
        val fresh = UUID.randomUUID()
        become(RecordingState.ASKING, fresh)
        tell(ASK, fresh)
    }

    /** The partner asked; this is your answer. */
    @Synchronized
    fun answer(yes: Boolean) {
        val asked = id
        if (state != RecordingState.ASKED || asked == null) return
        tell(if (yes) YES else NO, asked)
        if (yes) become(RecordingState.ON, asked) else become(RecordingState.NONE, null)
    }

    @Synchronized
    fun stop() {
        val current = id ?: return
        tell(STOP, current)
        become(RecordingState.NONE, null)
    }

    /** From the partner's phone. Anything that doesn't fit is ignored: it can never start a recording by itself. */
    @Synchronized
    fun received(body: ByteArray) {
        if (body.size != 17) return
        val theirs = ByteBuffer.wrap(body, 1, 16).let { UUID(it.long, it.long) }
        when (body[0]) {
            ASK -> when (state) {
                RecordingState.NONE -> become(RecordingState.ASKED, theirs)
                // Both asked at the same moment: that's two yeses. Both phones pick the same id.
                RecordingState.ASKING -> become(RecordingState.ON, minOf(id!!, theirs))
                else -> Unit
            }
            YES -> if (state == RecordingState.ASKING && theirs == id) become(RecordingState.ON, theirs)
            NO -> if (state == RecordingState.ASKING && theirs == id) become(RecordingState.NONE, null)
            STOP -> if (state != RecordingState.NONE) become(RecordingState.NONE, null)
        }
    }

    /** The call is over: nothing to tell anyone. */
    @Synchronized
    fun over() {
        if (state != RecordingState.NONE) become(RecordingState.NONE, null)
    }

    private fun become(next: RecordingState, with: UUID?) {
        state = next
        id = with
        changed(next, with?.toString())
    }

    private fun tell(what: Byte, about: UUID) = send(ByteBuffer.allocate(17).put(what).putLong(about.mostSignificantBits).putLong(about.leastSignificantBits).array())

    private companion object {
        const val ASK: Byte = 1
        const val YES: Byte = 2
        const val NO: Byte = 3
        const val STOP: Byte = 4
    }
}

/**
 * This phone's own voice during a recording, in memory until it ends: packets as in a voice message, 20 ms each. While the
 * microphone gives nothing, the gap is filled, so both voices stay in step from the moment you agreed.
 */
class OwnTrack(val id: String, private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val began = now()
    private val packets = ByteArrayOutputStream()
    private var count = 0

    @Synchronized
    fun add(packet: ByteArray) {
        if (count >= MOST || packet.isEmpty() || packet.size > 0xFFFF) return
        val due = ((now() - began) / 20).coerceAtMost(MOST.toLong()).toInt()
        // A packet with only its first byte says "nothing was sent" in Opus.
        if (due - count > LATE) while (count < due) write(byteArrayOf((packet[0].toInt() and 0xFC).toByte()))
        write(packet)
    }

    private fun write(packet: ByteArray) {
        packets.write(packet.size ushr 8)
        packets.write(packet.size and 0xFF)
        packets.write(packet)
        count++
    }

    @Synchronized
    fun take(): Pair<ByteArray, Long> = packets.toByteArray() to count * 20L

    private companion object {
        /** Later than this many packets is a gap, not just the encoder taking its time. */
        const val LATE = 15
        /** Two hours. */
        const val MOST = 2 * 60 * 60 * 50
    }
}
