package app.pocketcalc.call

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import app.pocketcalc.BuildConfig
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Voice for a call: the microphone, through the phone's echo canceller and noise suppressor, into
 * Opus packets of 20 ms; and the partner's packets back out to the earpiece or speaker.
 *
 * Tor delivers every packet, in order, but unevenly: a short stall, then a burst. Playback keeps a
 * small cushion and, after a burst, skips the oldest audio instead of letting the delay grow.
 */
class CallAudio(private val onPacket: (ByteArray) -> Unit) {
    @Volatile var muted = false
    @Volatile private var running = false
    private val incoming = LinkedBlockingDeque<ByteArray>()
    private var threads = emptyList<Thread>()

    fun start() {
        running = true
        threads = listOf(
            thread(name = "call-capture") { guarded("capture", ::capture) },
            thread(name = "call-playback") { guarded("playback", ::playback) },
        )
    }

    fun play(packet: ByteArray) {
        incoming.offer(packet)
        while (incoming.size > MAX_QUEUED) incoming.pollFirst()
    }

    fun stop() {
        running = false
        threads.forEach { it.join(500) }
    }

    private fun guarded(what: String, body: () -> Unit) {
        try {
            body()
        } catch (failed: Exception) {
            // No microphone or speaker (or a codec problem): the call carries on, silent in that direction.
            if (BuildConfig.DEBUG) Log.w(TAG, "$what stopped: ${failed.javaClass.simpleName}")
        }
    }

    @SuppressLint("MissingPermission") // The call screen asks for the microphone before any call starts.
    private fun capture() {
        val minBuffer = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuffer, FRAME_BYTES * 4),
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            throw IllegalStateException("no microphone")
        }
        val session = recorder.audioSessionId
        val effects = listOfNotNull(
            if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(session) else null,
            if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(session) else null,
            if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(session) else null,
        )
        effects.forEach { it.enabled = true }
        val encoder = MediaCodec.createEncoderByType(MIME).apply {
            configure(
                MediaFormat.createAudioFormat(MIME, RATE, 1).apply {
                    setInteger(MediaFormat.KEY_BIT_RATE, BITRATE)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, FRAME_BYTES)
                },
                null, null, MediaCodec.CONFIGURE_FLAG_ENCODE,
            )
            start()
        }
        val pcm = ByteArray(FRAME_BYTES)
        val info = MediaCodec.BufferInfo()
        var timeUs = 0L
        recorder.startRecording()
        try {
            while (running) {
                var read = 0
                while (read < FRAME_BYTES && running) {
                    val n = recorder.read(pcm, read, FRAME_BYTES - read)
                    if (n <= 0) break
                    read += n
                }
                // Muted still sends (silent) packets, so the partner's playback keeps its rhythm.
                if (muted || read < FRAME_BYTES) pcm.fill(0)
                val input = encoder.dequeueInputBuffer(10_000)
                if (input >= 0) {
                    encoder.getInputBuffer(input)!!.apply {
                        clear()
                        put(pcm, 0, FRAME_BYTES)
                    }
                    encoder.queueInputBuffer(input, 0, FRAME_BYTES, timeUs, 0)
                    timeUs += FRAME_US
                }
                while (true) {
                    val output = encoder.dequeueOutputBuffer(info, 0)
                    if (output < 0) break
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                        val packet = ByteArray(info.size)
                        encoder.getOutputBuffer(output)!!.apply {
                            position(info.offset)
                            get(packet)
                        }
                        onPacket(packet)
                    }
                    encoder.releaseOutputBuffer(output, false)
                }
            }
        } finally {
            runCatching { recorder.stop() }
            recorder.release()
            effects.forEach { it.release() }
            runCatching { encoder.stop() }
            encoder.release()
        }
    }

    private fun playback() {
        val decoder = MediaCodec.createDecoderByType(MIME).apply {
            configure(decoderFormat(), null, null, 0)
            start()
        }
        var track: AudioTrack? = null
        val info = MediaCodec.BufferInfo()
        var timeUs = 0L
        var waiting = true
        try {
            while (running) {
                // Ran dry: wait for a small cushion before playing again, so one late packet isn't a stutter each time.
                if (waiting && incoming.size < CUSHION) {
                    Thread.sleep(5)
                    continue
                }
                val packet = incoming.poll(100, TimeUnit.MILLISECONDS)
                if (packet == null) {
                    waiting = true
                    continue
                }
                waiting = false
                val input = decoder.dequeueInputBuffer(10_000)
                if (input >= 0) {
                    decoder.getInputBuffer(input)!!.apply {
                        clear()
                        put(packet)
                    }
                    decoder.queueInputBuffer(input, 0, packet.size, timeUs, 0)
                    timeUs += FRAME_US
                }
                while (true) {
                    val output = decoder.dequeueOutputBuffer(info, 0)
                    if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track?.release()
                        track = speaker(decoder.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE))
                        continue
                    }
                    if (output < 0) break
                    if (info.size > 0) {
                        val out = track ?: speaker(decoder.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)).also { track = it }
                        val pcm = ByteArray(info.size)
                        decoder.getOutputBuffer(output)!!.apply {
                            position(info.offset)
                            get(pcm)
                        }
                        out.write(pcm, 0, pcm.size)
                    }
                    decoder.releaseOutputBuffer(output, false)
                }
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
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(minBuffer, rate / 50 * 2 * 3))
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
            .also { it.play() }
    }

    /** Android's Opus decoder needs the stream header and its delays, which a live call never sends. */
    private fun decoderFormat(): MediaFormat = MediaFormat.createAudioFormat(MIME, RATE, 1).apply {
        val head = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("OpusHead".toByteArray(Charsets.US_ASCII))
            put(1) // version
            put(1) // channels
            putShort(PRE_SKIP.toShort())
            putInt(RATE)
            putShort(0) // output gain
            put(0) // channel mapping family
        }.array()
        setByteBuffer("csd-0", ByteBuffer.wrap(head))
        setByteBuffer("csd-1", ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(PRE_SKIP * 1_000_000_000L / 48_000).apply { flip() })
        setByteBuffer("csd-2", ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(80_000_000L).apply { flip() })
    }

    companion object {
        private const val TAG = "PocketcalcCall"
        private const val MIME = MediaFormat.MIMETYPE_AUDIO_OPUS
        private const val RATE = 16_000
        private const val BITRATE = 16_000
        private const val FRAME_BYTES = RATE / 50 * 2
        private const val FRAME_US = 20_000L
        private const val PRE_SKIP = 312
        // 60 ms of cushion; more than 300 ms waiting means we've fallen behind, so skip ahead.
        private const val CUSHION = 3
        private const val MAX_QUEUED = 15
    }
}
