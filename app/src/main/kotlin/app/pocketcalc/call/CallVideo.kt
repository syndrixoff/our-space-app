package app.pocketcalc.call

import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.Surface
import androidx.camera.core.ImageProxy
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The pictures of a call: this phone's camera into H.264 pieces, and theirs back onto the screen. They go the way the
 * voice goes, sealed like it: straight between the phones, or over Tor, smaller and fewer. Each of you turns on only
 * your own camera. Pictures are never recorded, also when the call is.
 */
class CallVideo(
    /** Sends a piece the best way there is right now. */
    private val sendPiece: (ByteArray) -> Unit,
    /** Asks them for a picture that stands alone. */
    private val askForKey: () -> Unit,
    /** Tells them which pictures came. */
    private val confirm: (Int) -> Unit,
    private val isDirect: () -> Boolean,
    private val isBehind: () -> Boolean,
    /** Their picture's shape, once known. */
    private val onShape: (width: Int, height: Int) -> Unit,
) {
    @Volatile private var closed = false

    // Out: all on the camera's own thread.
    private var encoder: Encoder? = null
    private val pace = VideoPace()
    @Volatile private var wantsKey = false
    @Volatile var sending = false

    /** A picture from the camera, upright. Called on one thread, which may wait here while the line is busy. */
    fun offer(image: ImageProxy) {
        if (closed || !sending) return
        val direct = isDirect()
        val now = SystemClock.elapsedRealtime()
        val number = pace.next(now, direct, behind = !direct && isBehind()) ?: return
        try {
            val every = if (direct) 1 else 2
            val width = image.width / every and 15.inv()
            val height = image.height / every and 15.inv()
            if (width < 16 || height < 16) return
            var made = encoder
            if (made == null || made.width != width || made.height != height || made.direct != direct) {
                made?.close()
                made = Encoder(width, height, direct)
                encoder = made
            }
            val frame = made.encode(image, every, key = wantsKey.also { wantsKey = false }) ?: return
            val pieces = VideoPieces.cut(number, frame)
            if (pieces == null) {
                // Too big to send, and the next ones would build on it.
                wantsKey = true
                return
            }
            pace.sent(now)
            CallMeter.picturesOut.incrementAndGet()
            for (piece in pieces) sendPiece(piece)
        } catch (failed: Exception) {
            // This phone's encoder gave up: a new one next time.
            encoder?.close()
            encoder = null
        }
    }

    /** The camera is off. On its thread, like [offer]. */
    fun stopped() {
        encoder?.close()
        encoder = null
    }

    fun keyWanted() {
        wantsKey = true
    }

    fun arrived(number: Int) = pace.arrived(number)

    // In: pieces are put together where they arrive, and shown by a thread of their own, so the voice never waits.
    private val joiner = VideoPieces.Joiner()
    private val waiting = ArrayBlockingQueue<VideoFrame>(QUEUE)
    @Volatile private var askedAt = 0L
    @Volatile private var surface: Surface? = null
    // Pictures had to be skipped: nothing makes sense until one that stands alone.
    @Volatile private var lost = true
    private var shape = 0 to 0

    @Synchronized
    fun received(piece: ByteArray) {
        if (closed) return
        val before = joiner.last
        val frame = joiner.add(piece)
        if (joiner.last != before) confirm(joiner.last)
        if (joiner.broken) return needKey()
        if (frame == null) return
        if (shape != frame.width to frame.height) {
            shape = frame.width to frame.height
            onShape(frame.width, frame.height)
        }
        if (surface == null) {
            lost = true
            return
        }
        if (lost && !frame.key) return needKey()
        if (frame.key) lost = false
        if (!waiting.offer(frame)) {
            lost = true
            needKey()
        }
    }

    private fun needKey() {
        val now = SystemClock.elapsedRealtime()
        if (now - askedAt < KEY_EVERY_MS) return
        askedAt = now
        askForKey()
    }

    /** Where to show them; null when it's gone, which has to be true before this returns. */
    fun showOn(next: Surface?) {
        synchronized(screen) {
            surface = next
            decoder?.close()
            decoder = null
            waiting.clear()
        }
        lost = true
        if (next != null) needKey()
    }

    private val screen = Any()
    private var decoder: Decoder? = null
    private val shower = thread(name = "call-video", isDaemon = true) {
        while (!closed) {
            val frame = runCatching { waiting.poll(200, TimeUnit.MILLISECONDS) }.getOrNull()
            synchronized(screen) {
                val on = surface ?: return@synchronized
                try {
                    if (frame != null) {
                        var made = decoder
                        if (made == null || made.width != frame.width || made.height != frame.height) {
                            made?.close()
                            decoder = null
                            if (!frame.key) return@synchronized
                            made = Decoder(frame.width, frame.height, on)
                            decoder = made
                        }
                        made.decode(frame)
                    } else decoder?.drain()
                } catch (failed: Exception) {
                    decoder?.close()
                    decoder = null
                    lost = true
                    needKey()
                }
            }
        }
        synchronized(screen) {
            decoder?.close()
            decoder = null
        }
    }

    /** The encoder is left to the camera's thread ([stopped]). */
    fun close() {
        closed = true
        shower.interrupt()
    }

    private class Encoder(val width: Int, val height: Int, val direct: Boolean) {
        private var config = ByteArray(0)
        private val info = MediaCodec.BufferInfo()
        private val codec = MediaCodec.createEncoderByType(MIME).also { codec ->
            try {
                codec.configure(
                    MediaFormat.createVideoFormat(MIME, width, height).apply {
                        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                        setInteger(MediaFormat.KEY_BIT_RATE, if (direct) DIRECT_BITS else TOR_BITS)
                        setInteger(MediaFormat.KEY_FRAME_RATE, if (direct) 15 else 5)
                        // A picture that stands alone is big: only now and then, and whenever they ask.
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, if (direct) 5 else 20)
                    },
                    null, null, MediaCodec.CONFIGURE_FLAG_ENCODE,
                )
                codec.start()
            } catch (failed: Exception) {
                codec.release()
                throw failed
            }
        }

        fun encode(image: ImageProxy, every: Int, key: Boolean): VideoFrame? {
            if (key) codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
            val input = codec.dequeueInputBuffer(20_000)
            if (input >= 0) {
                val into = checkNotNull(codec.getInputImage(input))
                fill(image, every, into)
                codec.queueInputBuffer(input, 0, width * height * 3 / 2, SystemClock.elapsedRealtimeNanos() / 1_000, 0)
            }
            while (true) {
                val output = codec.dequeueOutputBuffer(info, 80_000)
                if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
                if (output < 0) return null
                val data = ByteArray(info.size)
                codec.getOutputBuffer(output)!!.apply { position(info.offset) }.get(data)
                val flags = info.flags
                codec.releaseOutputBuffer(output, false)
                if (flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                    config = data
                    continue
                }
                val alone = flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                // With what a decoder needs to begin: they may only start watching now.
                return VideoFrame(alone, width, height, if (alone) config + data else data)
            }
        }

        private fun fill(image: ImageProxy, every: Int, into: Image) {
            // The middle of it, when the camera's shape doesn't divide evenly.
            val x = (image.width - width * every) / 4 * 2
            val y = (image.height - height * every) / 4 * 2
            for (i in 0..2) {
                val from = image.planes[i]
                val to = into.planes[i]
                val half = if (i == 0) 1 else 2
                copyPlane(
                    Plane(from.buffer.duplicate(), from.rowStride, from.pixelStride), x / half, y / half, every,
                    Plane(to.buffer, to.rowStride, to.pixelStride), width / half, height / half,
                )
            }
        }

        fun close() {
            runCatching { codec.stop() }
            codec.release()
        }
    }

    private class Decoder(val width: Int, val height: Int, on: Surface) {
        private val info = MediaCodec.BufferInfo()
        private val codec = MediaCodec.createDecoderByType(MIME).also { codec ->
            try {
                codec.configure(
                    MediaFormat.createVideoFormat(MIME, width, height).apply { if (Build.VERSION.SDK_INT >= 30) setInteger(MediaFormat.KEY_LOW_LATENCY, 1) },
                    on, null, 0,
                )
                codec.start()
            } catch (failed: Exception) {
                codec.release()
                throw failed
            }
        }

        fun decode(frame: VideoFrame) {
            val input = codec.dequeueInputBuffer(200_000)
            check(input >= 0) { "decoder stuck" }
            val buffer: ByteBuffer = codec.getInputBuffer(input)!!
            buffer.clear()
            buffer.put(frame.data)
            codec.queueInputBuffer(input, 0, frame.data.size, SystemClock.elapsedRealtimeNanos() / 1_000, 0)
            drain()
        }

        fun drain() {
            while (true) {
                val output = codec.dequeueOutputBuffer(info, 10_000)
                if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
                if (output < 0) return
                codec.releaseOutputBuffer(output, true)
                CallMeter.picturesShown.incrementAndGet()
            }
        }

        fun close() {
            runCatching { codec.stop() }
            codec.release()
        }
    }

    private companion object {
        const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC
        const val DIRECT_BITS = 700_000
        const val TOR_BITS = 60_000
        const val QUEUE = 12
        const val KEY_EVERY_MS = 1_000L
    }
}
