package app.pocketcalc.pet

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.PowerManager
import android.os.Build
import app.pocketcalc.BuildConfig
import app.pocketcalc.mind.Ears

/**
 * The pet's AI brain, shared by whoever needs it. Mochi's screen [open]s it (it loads in the background) and [close]s
 * it when the screen goes; a minute after the last close it's unloaded, and at once when the phone runs low on memory.
 * Its threads run at background priority, so drawing always comes first. Use it as the speaker's [PetGenerator]:
 * while it isn't loaded, [generate] returns null at once (a built-in line is said instead).
 */
object PetModelHost : PetGenerator {
    private const val UNLOAD_AFTER_MS = 60_000L
    private const val SPARE_BYTES = 300L * 1024 * 1024
    /** A "6 GB" phone reports about 5.5: the system keeps some for itself. */
    private const val ENOUGH_RAM = 5_300L * 1024 * 1024

    private val lock = Object()
    private var model: Brain? = null
    private var users = 0
    private var writing = 0
    private var retiring: Brain? = null
    private var reopen: Context? = null
    @Volatile private var power: PowerManager? = null
    @Volatile private var source = "Built-in lines"
    /** Tests only: try this model and no other. */
    @Volatile internal var debugOnly: Lfm? = null
    val debugSource get() = if (BuildConfig.DEBUG) source else ""
    // Prefer built-in lines while thermally throttled. Check again for each streamed sentence.
    private fun tooHot() = Build.VERSION.SDK_INT >= 29 &&
        (power?.currentThermalStatus ?: 0) >= PowerManager.THERMAL_STATUS_SEVERE
    private var loading = false
    private var watching = false
    private val worker by lazy { Handler(HandlerThread("pet-brain", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }.looper) }
    private val unload = Runnable { unloadNow() }

    /** True while the brain is in memory. */
    val loaded: Boolean get() = synchronized(lock) { model != null }

    /** One more screen wants the brain: loads it if it isn't (in the background), and cancels a pending unload. */
    fun open(context: Context) {
        val app = context.applicationContext
        synchronized(lock) {
            users++
            worker.removeCallbacks(unload)
            if (retiring != null) {
                reopen = app
                return
            }
            if (model != null || loading) return
            loading = true
        }
        worker.post { load(app) }
    }

    /**
     * Her brain just arrived on the phone (downloaded in the app): loaded now if her screen is showing, so she talks
     * with it straight away. After any load already under way, which may have looked before the file was there.
     */
    fun arrived(context: Context) {
        val app = context.applicationContext
        worker.post {
            synchronized(lock) {
                if (users == 0 || model != null || loading) return@post
                if (retiring != null) {
                    reopen = app
                    return@post
                }
                loading = true
            }
            load(app)
        }
    }

    /** On [worker], with [loading] set. */
    private fun load(app: Context) {
        power = app.getSystemService(PowerManager::class.java)
        if (!watching) {
            watching = true
            app.registerComponentCallbacks(LowMemory)
        }
        fun tryLoad(source: () -> java.io.File?) = runCatching {
            if (tooHot()) null else source()?.takeIf { !tooHot() && fits(app, it.length()) }
                ?.let { PetModel.load(app, it, PetPrompt.load(app).sampling) }
        }.getOrNull()
        val lfm = listOf(Lfm.SMALL, Lfm.BIG, Lfm.OMNI).filter { !BuildConfig.DEBUG || debugOnly == null || it == debugOnly }.firstNotNullOfOrNull { which ->
            runCatching {
                if (tooHot() || !fits(app, which)) null
                else Hardware.ways(app, which).firstNotNullOfOrNull { way ->
                    LfmFile.ready(app, way.file)?.takeIf { !tooHot() && fits(app, which) }?.let { file ->
                        val load = { Hardware.starting(app, way) { LfmModel.load(app, file, which, listOf(way.on.name))?.also { it.warm() } } }
                        if (which == Lfm.OMNI) apart.withLock(load) else load()
                    }
                }
            }.getOrNull()
        }
        val candidate = if (lfm != null) null else tryLoad { PetModelFile.candidate(app) }
        val loaded = lfm ?: candidate ?: tryLoad { PetModelFile.ready(app) }
        synchronized(lock) {
            loading = false
            // Everyone left while it loaded: it goes after the usual minute.
            model = loaded
            source = when {
                lfm != null -> "LFM ${lfm.which.name.lowercase()} on ${lfm.backend}"
                candidate != null -> "V2.3 " + BuildConfig.MOCHI_VOICE_SHA256.take(8)
                loaded != null -> "Release " + PetModelFile.SHA256.take(8)
                else -> "Built-in lines"
            }
            if (users == 0) worker.postDelayed(unload, UNLOAD_AFTER_MS)
        }
    }

    /**
     * Room for the brain ([bytes]) right now, without squeezing out everything else the phone is doing. If not, she
     * says her built-in lines; it's looked at again the next time her screen opens. Awake she takes about 2 GB (the
     * file, and a copy laid out for the processor), so never on a phone with less than 6 GB, however free it looks.
     */
    private fun fits(app: Context, bytes: Long): Boolean {
        val memory = ActivityManager.MemoryInfo().also { app.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        return !memory.lowMemory && canHold(memory.totalMem) && memory.availMem > bytes + SPARE_BYTES
    }

    private fun fits(app: Context, which: Lfm): Boolean {
        val memory = ActivityManager.MemoryInfo().also { app.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        return !memory.lowMemory && which.fits(memory.totalMem, memory.availMem)
    }

    /** A phone with [totalRam] bytes could ever hold her brain: a "6 GB" phone or bigger. */
    fun canHold(totalRam: Long): Boolean = totalRam >= ENOUGH_RAM

    /** This phone's RAM, all of it (not what's free now). */
    fun totalRam(context: Context): Long =
        ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.totalMem

    /** A screen is done with it: unloaded a minute after the last one, unless someone opens it again first. */
    fun close() {
        synchronized(lock) {
            if (users > 0) users--
            if (users == 0) {
                worker.removeCallbacks(unload)
                worker.postDelayed(unload, UNLOAD_AFTER_MS)
            }
        }
    }

    /** Detach immediately. Never block the worker waiting for JNI or free a live writer's handle. */
    fun unloadNow() {
        val m = synchronized(lock) {
            val m = model ?: return
            model = null
            source = "Built-in lines"
            m.cancel()
            if (writing > 0) {
                retiring = m
                return
            }
            m
        }
        m.close()
    }

    fun memoryFree(context: Context): Long =
        ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.availMem

    /**
     * Runs [work], which needs [bytes] of free memory. If there isn't that much, the brain is put away first and is back when
     * this returns, if a screen still wants it. Never while she is writing. Omni always makes way, however much is free: with
     * the speech model beside it the app took 7.4 GB. Slow: call off the main thread.
     */
    fun <T> aside(context: Context, bytes: Long, work: () -> T): T {
        if (memoryFree(context) >= bytes && !hears) return apart.withLock(work)
        val away = synchronized(lock) { if (writing > 0) null else model?.also { model = null; source = "Built-in lines" } } ?: return apart.withLock(work)
        away.close()
        try {
            return apart.withLock(work)
        } finally {
            arrived(context)
            // The worker does one thing at a time, so this waits for the loading.
            CountDownLatch(1).also { back -> worker.post(back::countDown) }.await(60, TimeUnit.SECONDS)
        }
    }

    /** Held by whatever mustn't be in memory together with Omni, and while Omni loads. */
    private val apart = ReentrantLock()

    /** A screen wants her brain, or it is Omni and still in memory: not the time to write recordings down. */
    val wanted: Boolean get() = synchronized(lock) { users > 0 || (model as? LfmModel)?.hears == true }

    /** Someone can type to her: only the LFM models hold a conversation, and only while one is in memory. */
    val talks: Boolean get() = synchronized(lock) { model is LfmModel }

    /** The model in memory can answer a recording itself. */
    val hears: Boolean get() = synchronized(lock) { (model as? LfmModel)?.hears == true }

    /** Her answer to someone talking to her (LfmTalk), typed or as [sound]; null if she can't right now. */
    fun talk(system: String, before: List<Said>, said: String, name: String, seed: Int, sound: ShortArray? = null, soFar: (String) -> Boolean): String? =
        write { it.resume(); (it as? LfmModel)?.takeIf { sound == null || it.hears }?.talk(system, before, said, name, seed, sound) { words -> !tooHot() && soFar(words) } }

    /** What a picture shows, in her words; null if she can't look right now. */
    fun see(jpeg: ByteArray): String? = write { it.resume(); (it as? LfmModel)?.see(jpeg) }

    /** Something is being written or looked at. */
    val busy: Boolean get() = synchronized(lock) { writing > 0 || loading }

    override fun generate(prompt: String, grammar: String, seed: Int): String? = write { it.generate(prompt, grammar, seed) }

    override fun generateStreaming(prompt: String, grammar: String, seed: Int, soFar: (String) -> Boolean): String? =
        write { it.generateStreaming(prompt, grammar, seed) { words -> !tooHot() && soFar(words) } }

    private inline fun write(reply: (Brain) -> String?): String? {
        if (tooHot()) return null
        val m = synchronized(lock) { model?.also { writing++ } } ?: return null
        // The model's own worker threads are made from this one and take its priority: below drawing.
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            return reply(m)
        } finally {
            synchronized(lock) {
                writing--
                if (writing == 0 && retiring === m) worker.post {
                    m.close()
                    val app = synchronized(lock) {
                        retiring = null
                        val pending = reopen
                        reopen = null
                        if (users > 0) pending else null
                    }
                    if (app != null) arrived(app)
                }
            }
        }
    }

    override fun cancel() {
        synchronized(lock) { model }?.cancel()
    }

    override fun resume() {
        synchronized(lock) { model }?.resume()
    }

    private object LowMemory : ComponentCallbacks2 {
        @Deprecated("Deprecated in Java")
        override fun onTrimMemory(level: Int) {
            // The phone is short of memory (or the app went to the background with the phone squeezed): let it go now.
            @Suppress("DEPRECATION")
            if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE
            ) {
                worker.post { letGo() }
            }
        }

        override fun onConfigurationChanged(newConfig: Configuration) = Unit

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() {
            worker.post { letGo() }
        }

        private fun letGo() {
            Ears.close()
            unloadNow()
        }
    }
}
