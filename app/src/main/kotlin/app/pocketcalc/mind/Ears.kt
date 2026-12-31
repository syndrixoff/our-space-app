package app.pocketcalc.mind

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import app.pocketcalc.data.Recordings
import app.pocketcalc.pet.Hardware
import app.pocketcalc.pet.LfmFile
import app.pocketcalc.pet.On
import app.pocketcalc.pet.PetModelHost
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Something that was said, and when in the recording. */
data class Heard(val fromMs: Long, val toMs: Long, val text: String)

/**
 * Speech to text, on this phone ([HearingService]). Once someone has spoken to her it stays until the talk is closed ([wake], [close]), if
 * there is plenty of memory. Otherwise it is loaded for each recording and let go after it, and where memory is short the model she talks with
 * makes room for it and comes back after.
 */
object Ears {
    /** The free memory it wants: Parakeet takes about 800 MB. Changed only by tests. */
    @Volatile internal var needs = 1_000_000_000L

    /** Beside the model she talks with and the search model, this much must still be free before it stays. */
    private const val PLENTY = 1_800_000_000L

    /** Someone is speaking to her: keep it once it is loaded. */
    @Volatile private var staying = false
    // Only touched inside @Synchronized.
    private var link: ServiceConnection? = null
    private var ears: IBinder? = null
    /** Loaded and waiting for something to be said. */
    @Volatile var awake = false
        private set

    /** Tests only: run it here and nowhere else. */
    @Volatile internal var only: On? = null
    /** Where it last ran, for tests. */
    @Volatile internal var on: On? = null
        private set

    /** The speech model is on this phone, and Android is new enough for it. */
    fun can(context: Context): Boolean = Build.VERSION.SDK_INT >= HearingService.MIN_SDK && LfmFile.any(context, Sense.HEARING)

    /** What was said in [pcm] (16 kHz, mono), in order; empty if nothing was. Null if it couldn't listen. Slow: call off the main thread. */
    fun hear(context: Context, pcm: ShortArray): List<Heard>? = if (!can(context)) null else if (awake) listen(context, pcm) else withRoom(context) { listen(context, pcm) }

    /** Loads it ahead of time and keeps it until [close], if this phone has plenty of memory left. Slow: call off the main thread. */
    @Synchronized
    fun wake(context: Context) {
        if (!Mind.talking || !can(context) || PetModelHost.hears || PetModelHost.memoryFree(context) < PLENTY) return
        staying = true
        if (open(context) == null) letGo(context.applicationContext)
    }

    /** Nobody talks with her any more, or memory is short: it goes, after what it is writing down now. Call off the main thread. */
    fun close() {
        staying = false
        synchronized(this) { app?.let(::letGo) }
    }

    private var app: Context? = null

    private fun letGo(app: Context) {
        awake = false
        ears = null
        link?.let { runCatching { app.unbindService(it) } }
        link = null
    }

    /** Runs [work] with room to hear in. Around several recordings, so the model she talks with is put away only once. */
    fun <T> withRoom(context: Context, work: () -> T): T = PetModelHost.aside(context, needs, work)

    /**
     * The speech model, loaded; null if it can't be. The GPU comes last here: on the S25 it took 16 s to load there and 1.5 s on the
     * processor, to save 0.6 s on 14 s of speech (31 December 2026).
     */
    private fun open(context: Context): IBinder? {
        ears?.takeIf { it.isBinderAlive }?.let { return it }
        val app = context.applicationContext.also { app = it }
        letGo(app)
        if (PetModelHost.memoryFree(context) < needs) return null
        val bound = CountDownLatch(1)
        var service: IBinder? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                service = binder
                bound.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        link = connection
        if (!app.bindService(Intent(app, HearingService::class.java), connection, Context.BIND_AUTO_CREATE) || !bound.await(15, TimeUnit.SECONDS)) return null
        val binder = service ?: return null
        on = Hardware.ways(context, Sense.HEARING).filter { only == null || it.on == only }.sortedBy { it.on == On.GPU }.firstOrNull { way ->
            LfmFile.ready(context, way.file)?.let { file ->
                Hardware.starting(context, way) { ask(binder, HearingService.OPEN) { it.writeString(file.path); it.writeString(way.on.name) } }
            } != null
        }?.on ?: return null
        ears = binder
        awake = staying
        return binder
    }

    @Synchronized
    private fun listen(context: Context, pcm: ShortArray): List<Heard>? {
        return try {
            val binder = open(context) ?: return null
            val (reads, writes) = ParcelFileDescriptor.createPipe()
            val feeding = thread(name = "hearing") {
                runCatching {
                    ParcelFileDescriptor.AutoCloseOutputStream(writes).use { out ->
                        val bytes = ByteArray(32_000)
                        var at = 0
                        while (at < pcm.size) {
                            val n = minOf(bytes.size / 2, pcm.size - at)
                            for (i in 0 until n) {
                                bytes[i * 2] = pcm[at + i].toByte()
                                bytes[i * 2 + 1] = (pcm[at + i].toInt() shr 8).toByte()
                            }
                            out.write(bytes, 0, n * 2)
                            at += n
                        }
                    }
                }
            }
            val said = reads.use { sound -> ask(binder, HearingService.HEAR) { sound.writeToParcel(it, 0) } }
            feeding.join(1_000)
            said?.let(Recordings::read)
        } catch (gone: android.os.RemoteException) {
            null
        } finally {
            if (!awake || ears?.isBinderAlive != true) letGo(context.applicationContext)
        }
    }

    internal fun ask(binder: IBinder, code: Int, with: (Parcel) -> Unit): String? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            with(data)
            if (binder.transact(code, data, reply, 0)) reply.readString() else null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }
}
