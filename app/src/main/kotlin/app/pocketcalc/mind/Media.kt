package app.pocketcalc.mind

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import app.pocketcalc.media.VoicePlayer
import java.io.ByteArrayOutputStream
import java.nio.ByteOrder

/** Sound and pictures taken out of what someone shows Mochi, in memory only. */
object Media {
    /** A few pictures from a video, as JPEGs, and its sound, if it has any. */
    class Video(val frames: List<ByteArray>, val sound: ShortArray?)

    private const val FRAMES = 4
    private const val FRAME_EDGE = 768
    private const val MAX_SECONDS = 120

    /** Null if it isn't a video this phone can read. Slow: call off the main thread. */
    fun video(context: Context, uri: Uri): Video? {
        val frames = runCatching {
            val reader = MediaMetadataRetriever()
            try {
                reader.setDataSource(context, uri)
                val length = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
                // From the middle of each part, so not the black first and last pictures.
                (0 until FRAMES).mapNotNull { reader.getFrameAtTime(length * 1000 * (2 * it + 1) / (2 * FRAMES), MediaMetadataRetriever.OPTION_CLOSEST_SYNC) }
                    .map(::jpeg).distinctBy { it.contentHashCode() }
            } finally {
                reader.release()
            }
        }.getOrNull().orEmpty()
        return if (frames.isEmpty()) null else Video(frames, sound(context, uri))
    }

    private fun jpeg(frame: Bitmap): ByteArray {
        val scale = minOf(1f, FRAME_EDGE.toFloat() / maxOf(frame.width, frame.height))
        val small = Bitmap.createScaledBitmap(frame, maxOf(1, (frame.width * scale).toInt()), maxOf(1, (frame.height * scale).toInt()), true)
        return ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray()
    }

    /** The first two minutes of the sound in a file, 16 kHz mono; null if there is none. Slow. */
    fun sound(context: Context, uri: Uri): ShortArray? = runCatching {
        val source = MediaExtractor()
        try {
            source.setDataSource(context, uri, null)
            val track = (0 until source.trackCount).firstOrNull { source.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: return null
            source.selectTrack(track)
            decode(source.getTrackFormat(track)) { into ->
                val n = source.readSampleData(into, 0)
                if (n < 0 || source.sampleTime > MAX_SECONDS * 1_000_000L) null else (n to source.sampleTime).also { source.advance() }
            }
        } finally {
            source.release()
        }
    }.getOrNull()

    /** A voice message's sound ([VoicePlayer]'s packets), 16 kHz mono. */
    fun voice(clip: ByteArray): ShortArray? = runCatching {
        var at = 0
        var time = 0L
        decode(VoicePlayer.opusFormat()) { into ->
            val length = if (at + 2 <= clip.size) ((clip[at].toInt() and 0xFF) shl 8) or (clip[at + 1].toInt() and 0xFF) else 0
            if (length == 0 || at + 2 + length > clip.size) null
            else {
                into.put(clip, at + 2, length)
                at += 2 + length
                (length to time).also { time += 20_000 }
            }
        }
    }.getOrNull()

    /** Runs a decoder over what [next] puts in its buffer (size and time, or null at the end). */
    private fun decode(format: MediaFormat, next: (java.nio.ByteBuffer) -> Pair<Int, Long>?): ShortArray {
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        val all = Samples()
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var fed = false
            val info = MediaCodec.BufferInfo()
            while (true) {
                if (!fed) {
                    val input = codec.dequeueInputBuffer(5_000)
                    if (input >= 0) {
                        val got = next(codec.getInputBuffer(input)!!.apply { clear() })
                        if (got == null) codec.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM).also { fed = true }
                        else codec.queueInputBuffer(input, 0, got.first, got.second, 0)
                    }
                }
                val output = codec.dequeueOutputBuffer(info, 5_000)
                if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    rate = codec.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = codec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                } else if (output >= 0) {
                    val sound = codec.getOutputBuffer(output)!!.apply { position(info.offset); limit(info.offset + info.size) }.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                    val mono = ShortArray(sound.remaining() / channels) { var sum = 0; repeat(channels) { sum += sound.get() }; (sum / channels).toShort() }
                    all.add(mono, rate)
                    codec.releaseOutputBuffer(output, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
        }
        return all.take()
    }

    /** Collects sound and brings it to 16 kHz: the average of what falls into each new sample, or a line between two. */
    internal class Samples {
        private var out = ShortArray(HearingService.RATE * 10)
        private var size = 0
        private var at = 0.0
        private var before: Short = 0

        fun add(sound: ShortArray, rate: Int) {
            if (sound.isEmpty()) return
            val step = rate.toDouble() / HearingService.RATE
            while (at < sound.size) {
                val value = if (step <= 1.0) {
                    val i = at.toInt()
                    val a = if (i == 0) before else sound[i - 1]
                    a + (sound[i] - a) * (at - i)
                } else {
                    val from = at.toInt()
                    val to = minOf(sound.size, maxOf(from + 1, (at + step).toInt()))
                    var sum = 0.0
                    for (i in from until to) sum += sound[i]
                    sum / (to - from)
                }
                if (size == out.size) out = out.copyOf(size * 2)
                out[size++] = value.toInt().toShort()
                at += step
            }
            at -= sound.size
            before = sound.last()
        }

        fun take(): ShortArray = out.copyOf(size)
    }
}
