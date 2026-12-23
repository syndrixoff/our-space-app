package app.pocketcalc.pet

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
        if (!watching) {
            watching = true
            app.registerComponentCallbacks(LowMemory)
        }
        worker.post {
            val loaded = runCatching {
                PetModelFile.ready(app)?.let { PetModel.load(app, it, PetPrompt.load(app).sampling) }
            }.getOrNull()
            synchronized(lock) {
                loading = false
                // Everyone left while it loaded: it goes after the usual minute.
                model = loaded
                if (users == 0) worker.postDelayed(unload, UNLOAD_AFTER_MS)
            }
        }
    }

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

    override fun generate(prompt: String, grammar: String, seed: Int): String? {
        val m = synchronized(lock) { model?.also { writing++ } } ?: return null
        // The model's own worker threads are made from this one and take its priority: below drawing.
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        try {
            return m.generate(prompt, grammar, seed)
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
