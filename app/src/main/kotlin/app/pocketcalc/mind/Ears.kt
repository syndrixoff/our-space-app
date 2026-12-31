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
 * Speech to text, on this phone ([HearingService]). Loaded for each recording and let go after it. Where memory is short,
 * the model she talks with makes room for it and comes back after.
 */
object Ears {
    /** The free memory it wants: Parakeet takes about 800 MB. Changed only by tests. */
    @Volatile internal var needs = 1_000_000_000L

    /** Tests only: run it here and nowhere else. */
    @Volatile internal var only: On? = null
    /** Where it last ran, for tests. */
    @Volatile internal var on: On? = null
        private set

    /** The speech model is on this phone, and Android is new enough for it. */
    fun can(context: Context): Boolean = Build.VERSION.SDK_INT >= HearingService.MIN_SDK && LfmFile.any(context, Sense.HEARING)

    /** What was said in [pcm] (16 kHz, mono), in order; empty if nothing was. Null if it couldn't listen. Slow: call off the main thread. */
    fun hear(context: Context, pcm: ShortArray): List<Heard>? = if (!can(context)) null else withRoom(context) { listen(context, pcm) }

    /** Runs [work] with room to hear in. Around several recordings, so the model she talks with is put away only once. */
    fun <T> withRoom(context: Context, work: () -> T): T = PetModelHost.aside(context, needs, work)

    @Synchronized
    private fun listen(context: Context, pcm: ShortArray): List<Heard>? {
        if (PetModelHost.memoryFree(context) < needs) return null
        val app = context.applicationContext
        val bound = CountDownLatch(1)
        var service: IBinder? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                service = binder
                bound.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        if (!app.bindService(Intent(app, HearingService::class.java), connection, Context.BIND_AUTO_CREATE)) {
            runCatching { app.unbindService(connection) }
            return null
        }
        return try {
            if (!bound.await(15, TimeUnit.SECONDS)) return null
            val binder = service ?: return null
            on = Hardware.ways(context, Sense.HEARING).filter { only == null || it.on == only }.firstOrNull { way ->
                LfmFile.ready(context, way.file)?.let { file ->
                    Hardware.starting(context, way) { ask(binder, HearingService.OPEN) { it.writeString(file.path); it.writeString(way.on.name) } }
                } != null
            }?.on ?: return null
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
            app.unbindService(connection)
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
