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
 *
 * The phone's sound system can refuse the microphone or speaker, or die mid-call (it restarts on its own, or after a
 * phone restart): each side keeps trying to reopen, and [onTrouble] says which one isn't working right now.
 */
class CallAudio(private val onPacket: (ByteArray) -> Unit, private val onTrouble: (Trouble) -> Unit = {}) {
    /** What this phone can't do right now: record ([mic]) or play ([speaker]). */
    data class Trouble(val mic: Boolean = false, val speaker: Boolean = false)

    @Volatile var muted = false
    @Volatile private var running = false
    private val incoming = LinkedBlockingDeque<ByteArray>()
    private var threads = emptyList<Thread>()
    private var trouble = Trouble()

    fun start() {
        running = true
        threads = listOf(
            thread(name = "call-capture") { guarded("capture", { report { it.copy(mic = true) } }, ::capture) },
            thread(name = "call-playback") { guarded("playback", { report { it.copy(speaker = true) } }, ::playback) },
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

    /** Runs [body] until the call ends; whenever it fails (no microphone, no speaker, a codec), says so and tries again. */
    private fun guarded(what: String, failed: () -> Unit, body: () -> Unit) {
        while (running) {
            try {
                body()
            } catch (stopped: Exception) {
                if (BuildConfig.DEBUG) Log.w(TAG, "$what stopped: ${stopped.javaClass.simpleName} ${stopped.message?.take(60)}")
                if (!running) return
                failed()
                Thread.sleep(RETRY_MS)
            }
        }
    }

    @Synchronized
    private fun report(change: (Trouble) -> Trouble) {
        val now = change(trouble)
        if (now == trouble) return
        trouble = now
        onTrouble(now)
    }

    /** The voice-call microphone (with the phone's echo cancelling); the plain one if a phone refuses it; null if neither opens. */
    @SuppressLint("MissingPermission") // The call screen asks for the microphone before any call starts.
    private fun openRecorder(): AudioRecord? {
        val minBuffer = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        for (source in listOf(MediaRecorder.AudioSource.VOICE_COMMUNICATION, MediaRecorder.AudioSource.MIC)) {
            val recorder = runCatching {
                AudioRecord(source, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuffer, FRAME_BYTES * 4))
            }.getOrNull() ?: continue
            if (recorder.state == AudioRecord.STATE_INITIALIZED) return recorder
            recorder.release()
        }
        return null
    }

    private fun capture() {
        val recorder = openRecorder() ?: throw IllegalStateException("no microphone")
        val session = recorder.audioSessionId
        val effects = listOfNotNull(
            if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(session) else null,
            if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(session) else null,
            if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(session) else null,
        )
        effects.forEach { runCatching { it.enabled = true } }
        var encoder: MediaCodec? = null
        try {
            encoder = MediaCodec.createEncoderByType(MIME).apply {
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
            if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw IllegalStateException("microphone busy")
            report { it.copy(mic = false) }
            while (running) {
                var read = 0
                while (read < FRAME_BYTES && running) {
                    val n = recorder.read(pcm, read, FRAME_BYTES - read)
                    // The sound system died (it restarts by itself) or took the microphone away: open it again.
                    // Never carry on without it: a failed read returns at once, and silence would flood the call.
                    if (n <= 0) throw IllegalStateException("microphone stopped: $n")
                    read += n
                }
                if (!running) break
                // Muted still sends (silent) packets, so the partner's playback keeps its rhythm.
                if (muted) pcm.fill(0)
                CallMeter.heard(pcm, mine = true)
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
                        CallMeter.voiceOut.incrementAndGet()
                        onPacket(packet)
                    }
                    encoder.releaseOutputBuffer(output, false)
                }
            }
        } finally {
            runCatching { recorder.stop() }
            recorder.release()
            effects.forEach { runCatching { it.release() } }
            encoder?.let {
                runCatching { it.stop() }
                it.release()
            }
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
                        track = null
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
                        CallMeter.voicePlayed.incrementAndGet()
                        CallMeter.heard(pcm, mine = false)
                        // The sound system died (it restarts by itself): open the speaker again.
                        val written = out.write(pcm, 0, pcm.size)
                        if (written < 0) throw IllegalStateException("speaker stopped: $written")
                        report { it.copy(speaker = false) }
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

    /** Throws if the phone won't give us its earpiece or speaker. */
    private fun speaker(rate: Int): AudioTrack {
        val minBuffer = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(minBuffer, rate / 50 * 2 * 3))
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
        try {
            track.play()
        } catch (refused: IllegalStateException) {
            track.release()
            throw refused
        }
        return track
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
        /** Between tries at a microphone or speaker the phone refused. */
        private const val RETRY_MS = 1_000L
        // 60 ms of cushion; more than 300 ms waiting means we've fallen behind, so skip ahead.
        private const val CUSHION = 3
        private const val MAX_QUEUED = 15
    }
}
