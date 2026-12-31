package app.pocketcalc.media

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaRecorder
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlin.math.sqrt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** A recorded voice message: Opus packets (each with a 2-byte length), how long it lasts, and its waveform. */
class VoiceClip(val data: ByteArray, val durationMs: Long, val wave: String)

/**
 * Records a voice message straight into memory as Opus, the same codec as calls: about 2 KB a
 * second, so even the longest message is a quarter of a megabyte. Nothing touches the disk until it
 * is stored in the encrypted database. [level] is the loudness right now, 0 to 1, for the live meter.
 */
class VoiceRecorder {
    @Volatile private var running = false
    @Volatile private var failed = false
    // Once stop() has begun, a late cancel() (the recording bar leaving the screen) must not throw the clip away.
    @Volatile private var stopping = false
    @Volatile private var discarded = false
    @Volatile private var encodedUs = 0L
    private var worker: Thread? = null
    private val packets = ByteArrayOutputStream()
    private val levels = ArrayList<Float>()
    private var startedAt = 0L
    private val _level = MutableStateFlow(0f)
    val level: StateFlow<Float> = _level

    /** The time or size limit was reached and recording ended by itself: send it. */
    @Volatile var limitReached = false
        private set

    val elapsedMs: Long get() = if (startedAt == 0L) 0L else SystemClock.elapsedRealtime() - startedAt

    fun start() {
        running = true
        active = true
        startedAt = SystemClock.elapsedRealtime()
        worker = thread(name = "voice-record") {
            try {
                record()
            } catch (broken: Exception) {
                failed = true
            } finally {
                active = false
                if (discarded) packets.reset()
            }
        }
    }

    /** Ends recording for sending: from now on cancel() does nothing. Cheap; call it on the main thread, then stop(). */
    fun keep() {
        stopping = true
        running = false
    }

    /** Stops; the clip, or null if it was too short to be meant or the microphone failed. Call off the main thread. */
    fun stop(): VoiceClip? {
        stopping = true
        running = false
        worker?.join(3_000)
        val duration = encodedUs / 1_000
        if (failed || duration < MIN_MS || packets.size() == 0) return null
        return synchronized(levels) { VoiceClip(packets.toByteArray(), duration, Waveform.encode(levels)) }
    }

    /** Throws the recording away. Returns at once; the microphone is released a moment later. */
    fun cancel() {
        if (stopping) return
        discarded = true
        running = false
    }

    @SuppressLint("MissingPermission") // The chat asks for the microphone before recording.
    private fun record() {
        val frameBytes = RATE / 50 * 2
        val minBuffer = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val recorder = AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuffer, frameBytes * 8))
        check(recorder.state == AudioRecord.STATE_INITIALIZED) { "no microphone" }
        val effects = listOfNotNull(
            if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(recorder.audioSessionId) else null,
            if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(recorder.audioSessionId) else null,
        ).onEach { it.enabled = true }
        val encoder = MediaCodec.createEncoderByType(MIME).apply {
            configure(
                MediaFormat.createAudioFormat(MIME, RATE, 1).apply {
                    setInteger(MediaFormat.KEY_BIT_RATE, BITRATE)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, frameBytes)
                },
                null, null, MediaCodec.CONFIGURE_FLAG_ENCODE,
            )
            start()
        }
        val pcm = ByteArray(frameBytes)
        val info = MediaCodec.BufferInfo()
        var timeUs = 0L
        var sumSquares = 0.0
        var samples = 0
        recorder.startRecording()
        try {
            while (running) {
                // Two minutes, or the most that fits in one encrypted envelope, whichever comes first.
                if (timeUs >= MAX_MS * 1_000 || packets.size() >= MAX_BYTES) {
                    limitReached = true
                    break
                }
                var read = 0
                while (read < frameBytes && running) {
                    val n = recorder.read(pcm, read, frameBytes - read)
                    if (n <= 0) break
                    read += n
                }
                if (read < frameBytes) break
                val shorts = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                while (shorts.hasRemaining()) {
                    val v = shorts.get().toDouble()
                    sumSquares += v * v
                    samples++
                }
                // One waveform bar per 100 ms.
                if (samples >= RATE / 10) {
                    val loud = (sqrt(sumSquares / samples) / 5_000.0).coerceIn(0.0, 1.0)
                    val shaped = sqrt(loud).toFloat()
                    synchronized(levels) { levels.add(shaped) }
                    _level.value = shaped
                    sumSquares = 0.0
                    samples = 0
                }
                val input = encoder.dequeueInputBuffer(10_000)
                if (input >= 0) {
                    encoder.getInputBuffer(input)!!.apply {
                        clear()
                        put(pcm, 0, frameBytes)
                    }
                    encoder.queueInputBuffer(input, 0, frameBytes, timeUs, 0)
                    timeUs += FRAME_US
                    encodedUs = timeUs
                }
                drain(encoder, info)
            }
        } finally {
            runCatching { recorder.stop() }
            recorder.release()
            effects.forEach { it.release() }
            runCatching { encoder.stop() }
            encoder.release()
            _level.value = 0f
        }
    }

    private fun drain(encoder: MediaCodec, info: MediaCodec.BufferInfo) {
        while (true) {
            val output = encoder.dequeueOutputBuffer(info, 0)
            if (output < 0) break
            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size in 1..0xFFFF) {
                val packet = ByteArray(info.size)
                encoder.getOutputBuffer(output)!!.apply {
                    position(info.offset)
                    get(packet)
                }
                packets.write(info.size ushr 8)
                packets.write(info.size and 0xFF)
                packets.write(packet)
            }
            encoder.releaseOutputBuffer(output, false)
        }
    }

    companion object {
        const val MAX_MS = 120_000L
        const val MIN_MS = 600L
        /** Fits one envelope with room to spare (see WirePayload.MAX_MEDIA_CHARS), even if the encoder runs above its bitrate. */
        private const val MAX_BYTES = 290_000
        /** A voice message is being recorded right now: the app mustn't lock for lying still meanwhile. */
        @Volatile var active = false
            private set

        internal const val MIME = MediaFormat.MIMETYPE_AUDIO_OPUS
        internal const val RATE = 16_000
        private const val BITRATE = 16_000
        internal const val FRAME_US = 20_000L
    }
}

/** A waveform as 40 bars of 0 to 15, written as 40 hex digits: small enough to travel with the message. */
object Waveform {
    const val BARS = 40

    fun encode(levels: List<Float>): String {
        if (levels.isEmpty()) return "0".repeat(BARS)
        val peak = levels.max().coerceAtLeast(0.05f)
        return (0 until BARS).joinToString("") { bar ->
            val from = bar * levels.size / BARS
            val to = maxOf(from + 1, (bar + 1) * levels.size / BARS)
            val value = levels.subList(from, minOf(to, levels.size)).maxOrNull() ?: 0f
            "%x".format((value / peak * 15).toInt().coerceIn(0, 15))
        }
    }

    fun decode(wave: String): List<Float> =
        if (wave.isEmpty()) List(BARS) { 0.2f } else wave.map { (it.digitToIntOrNull(16) ?: 0) / 15f }
}

/**
 * Plays one voice message at a time, through the loudspeaker. [playing] says which and how far,
 * for the bubbles' play buttons and progress.
 */
object VoicePlayer {
    data class Playing(val uid: String, val progress: Float)

    private val _playing = MutableStateFlow<Playing?>(null)
    val playing: StateFlow<Playing?> = _playing
    @Volatile private var generation = 0

    /** Each voice message that played to its end. */
    private val _finished = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 4)
    val finished: kotlinx.coroutines.flow.SharedFlow<String> = _finished

    fun toggle(uid: String, clip: ByteArray, durationMs: Long) {
        if (_playing.value?.uid == uid) return stop()
        stop()
        val mine = ++generation
        _playing.value = Playing(uid, 0f)
        thread(name = "voice-play") {
            val whole = runCatching { play(mine, uid, clip, durationMs) }.isSuccess
            if (generation == mine) {
                _playing.value = null
                if (whole) _finished.tryEmit(uid)
            }
        }
    }

    fun stop() {
        generation++
        _playing.value = null
    }

    private fun play(mine: Int, uid: String, clip: ByteArray, durationMs: Long) {
        val decoder = MediaCodec.createDecoderByType(VoiceRecorder.MIME).apply {
            configure(opusFormat(), null, null, 0)
            start()
        }
        var track: AudioTrack? = null
        val info = MediaCodec.BufferInfo()
        var at = 0
        var timeUs = 0L
        var frames = 0
        var allQueued = false
        try {
            while (generation == mine) {
                if (!allQueued && at + 2 <= clip.size) {
                    val length = ((clip[at].toInt() and 0xFF) shl 8) or (clip[at + 1].toInt() and 0xFF)
                    at += 2
                    if (length <= 0 || at + length > clip.size) break
                    val input = decoder.dequeueInputBuffer(20_000)
                    if (input >= 0) {
                        decoder.getInputBuffer(input)!!.apply {
                            clear()
                            put(clip, at, length)
                        }
                        decoder.queueInputBuffer(input, 0, length, timeUs, 0)
                        timeUs += VoiceRecorder.FRAME_US
                    }
                    at += length
                } else if (!allQueued) {
                    val input = decoder.dequeueInputBuffer(20_000)
                    if (input >= 0) {
                        decoder.queueInputBuffer(input, 0, 0, timeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        allQueued = true
                    }
                }
                var ended = false
                while (true) {
                    val output = decoder.dequeueOutputBuffer(info, if (allQueued) 20_000 else 0)
                    if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
                    if (output < 0) break
                    if (info.size > 0) {
                        val out = track ?: speaker(decoder.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)).also { track = it }
                        val pcm = ByteArray(info.size)
                        decoder.getOutputBuffer(output)!!.apply {
                            position(info.offset)
                            get(pcm)
                        }
                        // Blocking write: playback paces itself.
                        out.write(pcm, 0, pcm.size)
                        frames++
                        if (frames % 5 == 0 && generation == mine) {
                            _playing.value = Playing(uid, (frames * 20f / durationMs.coerceAtLeast(1)).coerceIn(0f, 1f))
                        }
                    }
                    decoder.releaseOutputBuffer(output, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) ended = true
                }
                if (ended) break
            }
            if (generation == mine) {
                _playing.value = Playing(uid, 1f)
                Thread.sleep(150)
            }
        } finally {
            track?.let {
                runCatching { it.stop() }
                it.release()
            }
            runCatching { decoder.stop() }
            decoder.release()
        }
    }

    private fun speaker(rate: Int): AudioTrack {
        val minBuffer = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        return AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(minBuffer, rate / 5 * 2))
            .build()
            .also { it.play() }
    }

    /** Android's Opus decoder needs the stream header and its delays, which our packets don't carry. */
    internal fun opusFormat(): MediaFormat = MediaFormat.createAudioFormat(VoiceRecorder.MIME, VoiceRecorder.RATE, 1).apply {
        val preSkip = 312
        val head = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("OpusHead".toByteArray(Charsets.US_ASCII))
            put(1)
            put(1)
            putShort(preSkip.toShort())
            putInt(VoiceRecorder.RATE)
            putShort(0)
            put(0)
        }.array()
        setByteBuffer("csd-0", ByteBuffer.wrap(head))
        setByteBuffer("csd-1", ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(preSkip * 1_000_000_000L / 48_000).apply { flip() })
        setByteBuffer("csd-2", ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(80_000_000L).apply { flip() })
    }
}
