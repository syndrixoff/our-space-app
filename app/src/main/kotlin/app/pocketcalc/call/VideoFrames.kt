package app.pocketcalc.call

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/** One encoded picture (H.264). [key]: it stands alone; every other needs the ones before it. */
class VideoFrame(val key: Boolean, val width: Int, val height: Int, val data: ByteArray)

/**
 * Pictures cut into pieces small enough for one datagram, and so that on Tor the voice can pass between two of them.
 * A piece: the picture's number, which piece of how many, and its bytes.
 */
object VideoPieces {
    const val PIECE = 1_100
    private const val HEAD = 6
    private const val ABOUT = 5
    private const val MAX_PIECES = 255
    internal const val MAX_SIDE = 1_920

    /** Null if it's too big to send. */
    fun cut(number: Int, frame: VideoFrame): List<ByteArray>? {
        val whole = ByteBuffer.allocate(ABOUT + frame.data.size)
            .put(if (frame.key) 1 else 0).putShort(frame.width.toShort()).putShort(frame.height.toShort()).put(frame.data).array()
        val count = (whole.size + PIECE - 1) / PIECE
        if (count > MAX_PIECES) return null
        return List(count) { i ->
            val from = i * PIECE
            val size = minOf(PIECE, whole.size - from)
            ByteBuffer.allocate(HEAD + size).putInt(number).put(i.toByte()).put(count.toByte()).put(whole, from, size).array()
        }
    }

    /** Puts the pieces back together. Pieces come in order; on the direct path some never come. */
    class Joiner {
        private var number = -1
        private var next = 0
        private val whole = ByteArrayOutputStream()
        private var lastWhole = -1

        /** The number of the last picture that came whole. */
        val last: Int get() = lastWhole

        /** Pictures were lost, so the next ones mean nothing until one that stands alone. */
        var broken = true
            private set

        /** The picture this piece completes, if it can be shown. */
        fun add(piece: ByteArray): VideoFrame? {
            if (piece.size <= HEAD) return null
            val head = ByteBuffer.wrap(piece)
            val of = head.getInt()
            val index = head.get().toInt() and 0xFF
            val count = head.get().toInt() and 0xFF
            if (index == 0) {
                number = of
                next = 0
                whole.reset()
            }
            if (of != number || index != next || index >= count) {
                broken = true
                number = -1
                return null
            }
            whole.write(piece, HEAD, piece.size - HEAD)
            next++
            if (next < count) return null
            number = -1
            val bytes = whole.toByteArray()
            if (bytes.size <= ABOUT) return null
            val body = ByteBuffer.wrap(bytes)
            val key = body.get() == 1.toByte()
            val width = body.getShort().toInt()
            val height = body.getShort().toInt()
            if (width !in 16..MAX_SIDE || height !in 16..MAX_SIDE) return null
            if (of != lastWhole + 1) broken = true
            lastWhole = of
            if (key) broken = false
            return if (broken) null else VideoFrame(key, width, height, bytes.copyOfRange(ABOUT, bytes.size))
        }
    }
}

/**
 * When the next picture may be made. Over Tor few are on their way at a time, or they'd pile up inside it and the voice
 * would wait behind them: a slow line gives fewer pictures, not a longer delay.
 */
class VideoPace {
    private var sent = 0
    private var got = 0
    private var sentAt = Long.MIN_VALUE / 2

    /** The next picture's number, or null if it should wait. */
    @Synchronized
    fun next(nowMs: Long, direct: Boolean, behind: Boolean = false): Int? {
        if (nowMs - sentAt < (if (direct) DIRECT_GAP_MS else TOR_GAP_MS)) return null
        // The voice is already late: no more in front of it.
        if (behind && !direct) return null
        // Nothing back for a while: what was on its way is lost, or their word that it came is. Tor loses nothing, it is
        // only late, so there it takes much longer to give up on them.
        val lost = nowMs - sentAt >= if (direct) LOST_MS else TOR_LOST_MS
        if (sent - got >= (if (direct) DIRECT_AWAY else TOR_AWAY) && !lost) return null
        if (lost) got = sent
        return sent
    }

    @Synchronized
    fun sent(nowMs: Long) {
        sent++
        sentAt = nowMs
    }

    /** They have every picture up to and including [number]. */
    @Synchronized
    fun arrived(number: Int) {
        if (number in got until sent) got = number + 1
    }

    private companion object {
        const val DIRECT_GAP_MS = 62L
        const val TOR_GAP_MS = 200L
        const val DIRECT_AWAY = 20
        const val TOR_AWAY = 3
        const val LOST_MS = 3_000L
        const val TOR_LOST_MS = 15_000L
    }
}

/**
 * Whether the line over Tor has fallen behind, from the pings sent once a second: how old the newest one is that came back,
 * against the quickest there and back so far. A ping still on its way counts too, so a stall shows at once.
 */
class LineLag(private val everyMs: Long) {
    private var best = Long.MAX_VALUE
    private var answered = Long.MIN_VALUE

    /** The ping sent at [sentMs] came back at [nowMs]. */
    @Synchronized
    fun answered(sentMs: Long, nowMs: Long) {
        best = minOf(best, nowMs - sentMs)
        answered = maxOf(answered, sentMs)
    }

    @Synchronized
    fun behind(nowMs: Long): Boolean = answered != Long.MIN_VALUE && nowMs - answered > best + everyMs + SLACK_MS

    private companion object {
        const val SLACK_MS = 1_200L
    }
}

/** One plane of a picture, as Android hands it over: bytes [step] apart in rows [row] apart. */
class Plane(val bytes: ByteBuffer, val row: Int, val step: Int)

/** Copies [w] x [h] bytes of [from], starting at [x], [y] and taking every [every]th, into [to]. */
internal fun copyPlane(from: Plane, x: Int, y: Int, every: Int, to: Plane, w: Int, h: Int) {
    val line = ByteArray(w)
    for (j in 0 until h) {
        val source = (y + j * every) * from.row + x * from.step
        val target = j * to.row
        if (every == 1 && from.step == 1 && to.step == 1) {
            from.bytes.position(source)
            from.bytes.get(line, 0, w)
            to.bytes.position(target)
            to.bytes.put(line, 0, w)
        } else {
            val jump = every * from.step
            for (i in 0 until w) to.bytes.put(target + i * to.step, from.bytes.get(source + i * jump))
        }
    }
}
