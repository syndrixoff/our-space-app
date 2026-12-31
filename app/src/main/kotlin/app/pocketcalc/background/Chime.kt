package app.pocketcalc.background

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/** Two soft notes for a message that comes while the chat is open. As a notification sound, a silenced phone stays silent. */
object Chime {
    private const val RATE = 24_000
    private const val GAP_MS = 1_500L
    @Volatile private var last = 0L

    fun play() {
        val now = SystemClock.elapsedRealtime()
        if (now - last < GAP_MS) return
        last = now
        thread(name = "chime", isDaemon = true) {
            runCatching {
                val sound = notes()
                val track = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(sound.size * 2)
                    .build()
                try {
                    track.write(sound, 0, sound.size)
                    track.play()
                    Thread.sleep(sound.size * 1_000L / RATE + 60)
                } finally {
                    track.release()
                }
            }
        }
    }

    /** E, then B above it, each dying away; quiet, and starting and ending at nothing so it never clicks. */
    internal fun notes(): ShortArray {
        val second = RATE / 11
        return ShortArray(RATE * 2 / 5) { i ->
            fun note(hz: Double, from: Int): Double {
                if (i < from) return 0.0
                val t = (i - from) / RATE.toDouble()
                return sin(2 * PI * hz * t) * exp(-t * 13) * minOf(1.0, t * 200)
            }
            val left = (RATE * 2 / 5 - 1 - i) / (RATE / 50.0)
            ((note(659.3, 0) + note(987.8, second)) * 0.2 * minOf(1.0, left) * Short.MAX_VALUE).toInt().toShort()
        }
    }
}
