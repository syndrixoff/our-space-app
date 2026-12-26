package app.pocketcalc.data

import kotlin.math.min

/** Where [UnlockThrottle] keeps its numbers between runs. */
interface ThrottleStore {
    var failures: Int
    /** The phone's uptime (ms) at the last wrong try. */
    var failedAt: Long
    /** Which boot of the phone that was in (Settings.Global.BOOT_COUNT). */
    var failedInBoot: Int
}

/**
 * Slows passphrase guessing on the phone itself: after 3 wrong passphrases, each try waits twice as long as the one
 * before, up to 5 minutes. Measured on the phone's uptime, not its clock, so setting the clock forward doesn't skip
 * the wait; restarting the phone doesn't either: after a restart the wait runs again from boot. Plain numbers
 * ([uptime], [boot] and a [store]), so it's tested off the phone.
 */
class UnlockThrottle(private val store: ThrottleStore, private val uptime: () -> Long, private val boot: () -> Int) {
    /** Seconds to wait before the next try is allowed. */
    fun secondsLeft(): Long {
        val wait = waitFor(store.failures) * 1000
        if (wait == 0L) return 0
        val now = uptime()
        // Same boot: the wait counts from the wrong try. A restart since (or uptime going back, which only a restart
        // does): it counts from the boot, so restarting never shortens it.
        val waited = if (store.failedInBoot == boot() && now >= store.failedAt) now - store.failedAt else now
        return ((wait - waited + 999) / 1000).coerceAtLeast(0)
    }

    /** Records a wrong try; returns how many seconds to wait now. */
    fun recordFailure(): Long {
        store.failures = store.failures + 1
        store.failedAt = uptime()
        store.failedInBoot = boot()
        return waitFor(store.failures)
    }

    fun reset() {
        store.failures = 0
        store.failedAt = 0
        store.failedInBoot = 0
    }

    companion object {
        /** Seconds to wait after [failures] wrong tries. */
        fun waitFor(failures: Int): Long = if (failures < 3) 0L else min(300L, 1L shl min(failures - 3, 9))
    }
}

/**
 * Counts wrong secret codes typed at the cover (calculator or notes). While the vault is open in memory (a quick lock)
 * the code is all that stands between the cover and the messages, so after [LIMIT] wrong codes in a row it asks for a
 * full lock: the key is wiped and the passphrase is needed again. The cover itself carries on as a calculator, so
 * whoever is guessing learns nothing. A right code clears the count.
 */
class WrongCodes {
    private var wrong = 0

    /** Records a code try; true when it's time to lock fully. */
    fun record(right: Boolean): Boolean {
        if (right) {
            wrong = 0
            return false
        }
        wrong++
        if (wrong < LIMIT) return false
        wrong = 0
        return true
    }

    companion object {
        const val LIMIT = 5
    }
}
