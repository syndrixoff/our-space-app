package app.pocketcalc.call

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import app.pocketcalc.mind.Media
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Plays both voices of a recorded call together, from anywhere in it. */
object CallPlayer {
    data class Playing(val id: String, val ms: Long)

    private const val RATE = 16_000
    private const val FRAME = RATE / 50
    /** Decoded this much at a time, each piece from a little earlier so the pieces join without a click. */
    private const val PIECE = 250
    private const val WARM = 5

    private val _playing = MutableStateFlow<Playing?>(null)
    val playing: StateFlow<Playing?> = _playing
    @Volatile private var generation = 0

    fun play(id: String, tracks: List<ByteArray>, fromMs: Long) {
        val mine = ++generation
        _playing.value = Playing(id, fromMs)
        thread(name = "call-play") {
            runCatching { run(mine, id, tracks.map(::packets), fromMs) }
            if (generation == mine) _playing.value = null
        }
    }

    fun stop() {
        generation++
        _playing.value = null
    }

    private fun run(mine: Int, id: String, tracks: List<List<ByteArray>>, fromMs: Long) {
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(RATE / 2).build()
        try {
            track.play()
            var at = (fromMs / 20).toInt()
            while (generation == mine && tracks.any { at < it.size }) {
                val mixed = mix(tracks.map { piece(it, at, PIECE) })
                var from = 0
                while (from < mixed.size && generation == mine) {
                    from += track.write(mixed, from, minOf(FRAME * 5, mixed.size - from)).also { check(it > 0) }
                    if (generation == mine) _playing.value = Playing(id, at * 20L + from * 1000L / RATE)
                }
                at += PIECE
            }
        } finally {
            runCatching { track.stop() }
            track.release()
        }
    }

    internal fun packets(track: ByteArray): List<ByteArray> = buildList {
        var at = 0
        while (at + 2 <= track.size) {
            val size = ((track[at].toInt() and 0xFF) shl 8) or (track[at + 1].toInt() and 0xFF)
            if (size == 0 || at + 2 + size > track.size) break
            add(track.copyOfRange(at + 2, at + 2 + size))
            at += 2 + size
        }
    }

    /** [count] packets from [from] on, as sound; silence where the track is over. */
    fun piece(packets: List<ByteArray>, from: Int, count: Int): ShortArray {
        val sound = ShortArray(count * FRAME)
        if (from >= packets.size) return sound
        val here = packets.subList(from, minOf(packets.size, from + count))
        val decoded = Media.voice(join(packets.subList(maxOf(0, from - WARM), from) + here)) ?: return sound
        val want = here.size * FRAME
        val have = minOf(want, decoded.size)
        decoded.copyInto(sound, want - have, decoded.size - have, decoded.size)
        return sound
    }

    fun join(packets: List<ByteArray>): ByteArray = java.io.ByteArrayOutputStream().also { out ->
        for (p in packets) {
            out.write(p.size ushr 8)
            out.write(p.size and 0xFF)
            out.write(p)
        }
    }.toByteArray()

    internal fun mix(sounds: List<ShortArray>): ShortArray =
        ShortArray(sounds.maxOf { it.size }) { i -> sounds.sumOf { it.getOrElse(i) { 0 }.toInt() }.coerceIn(-32768, 32767).toShort() }
}
