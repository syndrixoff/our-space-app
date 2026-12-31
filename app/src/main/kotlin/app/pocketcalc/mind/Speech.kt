package app.pocketcalc.mind

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.pocketcalc.pet.LfmFile
import app.pocketcalc.pet.PetModelHost
import app.pocketcalc.pet.SosCalm
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Mochi's voice, made on this phone ([VoiceService]). It is loaded when she is spoken to and let go when she has been silent for a while. She answers aloud when
 * she was spoken to, unless that is switched off or the phone is silenced; typed words get a silent answer.
 */
object Speech {
    private const val PREFS = "settings"
    /** Phonon takes about 120 MB; the rest is to spare. */
    private const val NEEDS = 300_000_000L
    private const val PIECE = 4_096
    /** Silent this long, her voice leaves the memory again. It loads in a moment. */
    private const val REST_SECONDS = 45L

    /** She answers aloud when spoken to. */
    var aloud by mutableStateOf(true)
        private set

    private val worker = Executors.newSingleThreadScheduledExecutor { Thread(it, "speech").apply { isDaemon = true } }
    /** Goes up whenever she should be quiet: whatever was being said before stops. */
    private val turn = AtomicInteger()
    // Only touched on the worker.
    private var connection: ServiceConnection? = null
    private var voice: IBinder? = null
    private var resting: ScheduledFuture<*>? = null

    fun load(context: Context) { aloud = prefs(context).getBoolean("sp", true) }

    fun setAloud(context: Context, on: Boolean) {
        aloud = on
        prefs(context).edit().putBoolean("sp", on).apply()
        if (!on) stop()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun can(context: Context): Boolean = Build.VERSION.SDK_INT >= HearingService.MIN_SDK && LfmFile.any(context, Sense.VOICE)

    /** Loads her voice while someone is still speaking to her, so the answer doesn't wait for it. */
    fun wake(context: Context) {
        val app = context.applicationContext
        if (aloud && !silenced(app)) worker.execute { runCatching { ready(app) }; rest(app) }
    }

    /** Her answer to something said aloud. Advice about danger or a prying partner is never read out: that person may be in the room. */
    fun answer(context: Context, words: String) {
        if (aloud && mayBeHeard(words) && !silenced(context)) say(context, words)
    }

    /** Says [words] now, instead of anything she was saying. Never during an SOS, which has no AI. */
    fun say(context: Context, words: String) {
        val mine = turn.incrementAndGet()
        val app = context.applicationContext
        val plain = plain(words)
        if (plain.isEmpty() || SosCalm.active(System.currentTimeMillis())) return
        worker.execute { if (turn.get() == mine) { runCatching { ready(app)?.let { play(app, it, plain, mine) } }; rest(app) } }
    }

    fun stop() { turn.incrementAndGet() }

    /** Stops and lets the model go. */
    fun close(context: Context) {
        stop()
        val app = context.applicationContext
        worker.execute { letGo(app) }
    }

    /** On the worker, after each use: goes unless it is used again soon. */
    private fun rest(app: Context) {
        resting?.cancel(false)
        resting = worker.schedule({ letGo(app) }, REST_SECONDS, TimeUnit.SECONDS)
    }

    private fun letGo(app: Context) {
        connection?.let { runCatching { app.unbindService(it) } }
        connection = null
        voice = null
    }

    private fun ready(app: Context): IBinder? {
        voice?.takeIf { it.isBinderAlive }?.let { return it }
        letGo(app)
        if (!can(app) || PetModelHost.memoryFree(app) < NEEDS) return null
        val file = LfmFile.ready(app, Sense.VOICE) ?: return null
        val bound = CountDownLatch(1)
        var binder: IBinder? = null
        val link = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                binder = service
                bound.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        connection = link
        val there = app.bindService(Intent(app, VoiceService::class.java), link, Context.BIND_AUTO_CREATE) && bound.await(15, TimeUnit.SECONDS)
        val opened = binder?.takeIf { there && Ears.ask(it, VoiceService.OPEN) { data -> data.writeString(file.path) } != null }
        if (opened == null) letGo(app)
        voice = opened
        return opened
    }

    private fun play(app: Context, voice: IBinder, words: String, mine: Int) {
        val (reads, writes) = ParcelFileDescriptor.createPipe()
        // Its copy of the writing end has to be closed here too, or the reading would never end.
        val making = thread(name = "speech-making", isDaemon = true) {
            writes.use { runCatching { Ears.ask(voice, VoiceService.SAY) { data -> data.writeString(words); it.writeToParcel(data, 0) } } }
        }
        val how = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        val manager = app.getSystemService(AudioManager::class.java)
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(how)
            // A call or an alarm: she stops.
            .setOnAudioFocusChangeListener { if (it == AudioManager.AUDIOFOCUS_LOSS || it == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) stop() }.build()
        var track: AudioTrack? = null
        try {
            if (manager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
            val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(VoiceService.RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
            val least = AudioTrack.getMinBufferSize(VoiceService.RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val out = AudioTrack.Builder().setAudioAttributes(how).setAudioFormat(format).setBufferSizeInBytes(maxOf(least, PIECE) * 2).build().also { track = it }
            out.play()
            var written = 0
            ParcelFileDescriptor.AutoCloseInputStream(reads).use { sound ->
                val bytes = ByteArray(PIECE)
                var held = 0
                while (turn.get() == mine) {
                    val n = sound.read(bytes, held, bytes.size - held)
                    if (n < 0) break
                    held += n
                    // Whole samples only; half of one waits for its other half.
                    val whole = held and 1.inv()
                    if (out.write(bytes, 0, whole) < 0) break
                    written += whole / 2
                    if (held > whole) bytes[0] = bytes[whole]
                    held -= whole
                }
            }
            if (turn.get() == mine) {
                out.stop()
                val until = System.currentTimeMillis() + 3_000
                while (turn.get() == mine && out.playbackHeadPosition < written && System.currentTimeMillis() < until) Thread.sleep(20)
            }
        } finally {
            runCatching { reads.close() }
            track?.run { runCatching { pause(); flush() }; release() }
            manager.abandonAudioFocusRequest(focus)
            making.join(2_000)
        }
    }

    private fun silenced(context: Context) = context.getSystemService(AudioManager::class.java).ringerMode == AudioManager.RINGER_MODE_SILENT

    internal fun mayBeHeard(words: String): Boolean = words != Mind.CALM && !app.pocketcalc.pet.LfmTalk.isFixed(words)

    /** The words without pictures and signs a voice would stumble over. */
    internal fun plain(words: String): String =
        words.replace(Regex("[\\p{Cf}*_~`#]"), "").replace(Regex("[\\p{So}\\p{Sk}\\p{Cs}]"), " ").replace('\u2019', '\'').replace(Regex("\\s+"), " ").trim()

    internal fun pcm(samples: FloatArray): ByteArray = ByteArray(samples.size * 2).also { bytes ->
        samples.forEachIndexed { i, s ->
            val v = (s.coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt()
            bytes[i * 2] = v.toByte()
            bytes[i * 2 + 1] = (v shr 8).toByte()
        }
    }
}
