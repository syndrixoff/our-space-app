package app.pocketcalc.background

import android.content.Context
import android.os.PowerManager

/** Short CPU wake locks around network work, so deep sleep can't freeze a delivery half-way. Never held open-ended. */
object Wake {
    @Volatile private var lock: PowerManager.WakeLock? = null

    fun lease(context: Context, millis: Long) {
        val held = lock ?: synchronized(this) {
            lock ?: context.applicationContext.getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "calc:sync")
                .apply { setReferenceCounted(false) }
                .also { lock = it }
        }
        held.acquire(millis)
    }
}
