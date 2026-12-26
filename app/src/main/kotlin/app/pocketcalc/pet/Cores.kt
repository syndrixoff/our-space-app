package app.pocketcalc.pet

import java.io.File

/** How many of this phone's processor cores are fast ones: phones differ, from 2 fast and 6 slow to 8 nearly alike. */
object Cores {
    private const val FEWEST = 2
    /** More than this only wait for memory. */
    private const val MOST = 4

    fun fast(): Int = fast(
        (0 until Runtime.getRuntime().availableProcessors()).mapNotNull { cpu ->
            runCatching { File("/sys/devices/system/cpu/cpu$cpu/cpufreq/cpuinfo_max_freq").readText().trim().toLong() }.getOrNull()
        },
    )

    /** The cores within 17% of the quickest one's top speed, from 2 to 4; 2 when the phone won't say. */
    fun fast(speeds: List<Long>): Int {
        val top = speeds.maxOrNull() ?: return FEWEST
        return speeds.count { it >= top * 0.83 }.coerceIn(FEWEST, MOST)
    }
}
