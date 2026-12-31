package app.pocketcalc.move

import app.pocketcalc.crypto.Crypto
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Who does what, in what order, when everything moves from the old phone to the new one. The two must never both be you:
 * they'd use the same keys and the partner's phone would lose messages to one or the other. So:
 *
 *  1. The new phone takes everything, checks it and makes it its own, but doesn't use it yet: READY.
 *  2. The old phone writes down that it has stopped, and only then says GO.
 *  3. The new phone starts using it: DONE. The old one can be erased.
 *
 * If the line breaks before 2, nothing has changed on either phone. After it, the old phone can't know whether its GO
 * arrived, so it asks its owner to look at the new one.
 */
object MoveDeal {
    const val VERSION = 1

    private const val OFFER = 1
    private const val YES = 2
    private const val NO = 3
    private const val DATA = 4
    private const val END = 5
    private const val WORKING = 6
    private const val READY = 7
    private const val GO = 8
    private const val DONE = 9

    /** Why the new phone won't take it. */
    enum class Refusal { OLDER_APP, NO_SPACE, NOT_EMPTY }

    class Refused(val why: Refusal) : IOException("refused: $why")

    enum class Sent {
        /** The new phone has it and is using it. */
        DONE,
        /** This phone has stopped, but the new one never said it started: only a person can look. */
        UNSURE,
    }

    /**
     * The old phone. [stop] must leave a mark that lasts (this phone doesn't use its keys again until someone says the
     * move failed); it runs once the new phone has everything safe. Throws if it didn't get that far: nothing changed then.
     */
    fun send(line: MoveChannel, file: File, key: ByteArray, schema: Int, stop: () -> Unit, progress: (Float) -> Unit): Sent {
        val size = file.length()
        val offer = ByteBuffer.allocate(4 + 4 + 8 + 32).putInt(VERSION).putInt(schema).putLong(size).put(key).array()
        line.send(OFFER, offer)
        Crypto.wipe(offer)
        val (answer, why) = line.receive()
        if (answer == NO) throw Refused(Refusal.entries.getOrElse(why.firstOrNull()?.toInt() ?: 0) { Refusal.OLDER_APP })
        if (answer != YES) throw IOException("unexpected $answer")
        val block = ByteArray(MoveChannel.BLOCK)
        var done = 0L
        file.inputStream().use { from ->
            while (true) {
                val n = from.read(block)
                if (n < 0) break
                line.send(DATA, block, n)
                done += n
                progress(done.toFloat() / size)
            }
        }
        // The file changed under us: what arrived isn't whole.
        if (done != size) throw IOException("changed while it was sent")
        line.send(END)
        while (true) when (val said = line.receive().first) {
            WORKING -> Unit
            READY -> break
            else -> throw IOException("unexpected $said")
        }
        stop()
        return try {
            line.send(GO)
            var said = line.receive().first
            while (said == WORKING) said = line.receive().first
            if (said == DONE) Sent.DONE else Sent.UNSURE
        } catch (broke: IOException) {
            Sent.UNSURE
        }
    }

    /**
     * The new phone. What comes in goes to [into]; [check] makes sure of it and makes it this phone's own with the key it
     * came with; [use] puts it in place, only after the old phone has stopped. Throws if it got anything less than all of
     * it, and then [into] is deleted.
     */
    fun receive(line: MoveChannel, into: File, schema: Int, empty: Boolean, check: (File, ByteArray) -> Unit, use: (File) -> Unit, progress: (Float) -> Unit) {
        var used = false
        try {
            val (type, body) = line.receive()
            if (type != OFFER || body.size != 48) throw IOException("unexpected $type")
            val offer = ByteBuffer.wrap(body)
            val version = offer.int
            val theirs = offer.int
            val size = offer.long
            val key = ByteArray(32).also(offer::get)
            Crypto.wipe(body)
            val no = when {
                !empty -> Refusal.NOT_EMPTY
                version != VERSION || theirs > schema -> Refusal.OLDER_APP
                size <= 0 -> throw IOException("nothing to move")
                // Making it this phone's own writes it out once more. Never doubled as a number: a huge one would wrap round.
                size > (into.absoluteFile.parentFile?.usableSpace ?: 0L) / 2 - SPARE -> Refusal.NO_SPACE
                else -> null
            }
            if (no != null) {
                line.send(NO, byteArrayOf(no.ordinal.toByte()))
                throw Refused(no)
            }
            line.send(YES)
            var got = 0L
            into.outputStream().use { out ->
                while (true) {
                    val (kind, bytes) = line.receive()
                    if (kind == END) break
                    if (kind != DATA) throw IOException("unexpected $kind")
                    got += bytes.size
                    if (got > size) throw IOException("more than was offered")
                    out.write(bytes)
                    progress(got.toFloat() / size)
                }
                out.fd.sync()
            }
            if (got != size) throw EOFException("only a part")
            // Checking a big one takes a while; the old phone hears that this one is still there.
            val pulse = Executors.newSingleThreadScheduledExecutor()
            try {
                pulse.scheduleWithFixedDelay({ runCatching { line.send(WORKING) } }, PULSE_S, PULSE_S, TimeUnit.SECONDS)
                check(into, key)
            } finally {
                pulse.shutdownNow()
                pulse.awaitTermination(10, TimeUnit.SECONDS)
                Crypto.wipe(key)
            }
            line.send(READY)
            val next = line.receive().first
            if (next != GO) throw IOException("unexpected $next")
            use(into)
            used = true
            // It's ours now, whether or not the old phone hears it.
            runCatching { line.send(DONE) }
        } finally {
            if (!used) into.delete()
        }
    }

    private const val SPARE = 50L * 1024 * 1024
    private const val PULSE_S = 5L
}
