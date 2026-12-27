package app.pocketcalc.pet

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.HandlerThread
import android.os.Process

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
    private var model: PetModel? = null
    private var users = 0
    private var writing = 0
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
                loading = true
            }
            load(app)
        }
    }

    /** On [worker], with [loading] set. */
    private fun load(app: Context) {
        if (!watching) {
            watching = true
            app.registerComponentCallbacks(LowMemory)
        }
        val loaded = runCatching {
            PetModelFile.ready(app)?.takeIf { fits(app, it.length()) }?.let { PetModel.load(app, it, PetPrompt.load(app).sampling) }
        }.getOrNull()
        synchronized(lock) {
            loading = false
            // Everyone left while it loaded: it goes after the usual minute.
            model = loaded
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

    /** Frees it now (any reply in progress is stopped first). The next [open] loads it again. */
    fun unloadNow() {
        val m = synchronized(lock) {
            val m = model ?: return
            model = null
            m.cancel()
            while (writing > 0) lock.wait(5_000)
            m
        }
        m.close()
    }

    override fun generate(prompt: String, grammar: String, seed: Int): String? = write { it.generate(prompt, grammar, seed) }

    override fun generateStreaming(prompt: String, grammar: String, seed: Int, soFar: (String) -> Boolean): String? =
        write { it.generateStreaming(prompt, grammar, seed, soFar) }

    private inline fun write(reply: (PetModel) -> String?): String? {
        val m = synchronized(lock) { model?.also { writing++ } } ?: return null
        // The model's own worker threads are made from this one and take its priority: below drawing.
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        try {
            return reply(m)
        } finally {
            synchronized(lock) {
                writing--
                lock.notifyAll()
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
                worker.post { unloadNow() }
            }
        }

        override fun onConfigurationChanged(newConfig: Configuration) = Unit

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() {
            worker.post { unloadNow() }
        }
    }
}
