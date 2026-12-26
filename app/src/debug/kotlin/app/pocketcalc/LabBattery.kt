package app.pocketcalc

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.pocketcalc.ui.Mochi3DState
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.delay

/*
 * Debug builds only: how much battery Mochi uses, idle, in 2D and in 3D. It waits until the phone is unplugged
 * (the current can't be read while charging), settles, then samples the battery current once a second for 3 minutes
 * in 2D and 3 minutes in 3D. Results (numbers only) go to logcat ("MochiBattery") and to files/mochi_battery.txt,
 * readable after plugging back in with: adb shell run-as app.pocketcalc.debug cat files/mochi_battery.txt
 */
internal class LabBattery(private val context: Context) {
    var line by mutableStateOf("")
        private set
    var running by mutableStateOf(false)
        private set
    private val battery = context.getSystemService(BatteryManager::class.java)

    private fun plugged(): Boolean =
        (context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0

    private fun milliamps(): Float = abs(battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)) / 1000f

    /** [show3d] switches the lab between 2D and 3D. */
    suspend fun run(mochi3d: Mochi3DState, show3d: (Boolean) -> Unit) {
        running = true
        val out = StringBuilder()
        fun note(text: String) {
            out.append(text).append('\n')
            Log.i(TAG, text)
            runCatching { File(context.filesDir, "mochi_battery.txt").writeText(out.toString()) }
        }
        note("battery test started ${java.time.LocalDateTime.now()}")
        val waitFrom = SystemClock.elapsedRealtime()
        while (plugged()) {
            line = "Unplug the phone now: the test starts when it's on battery (${(SystemClock.elapsedRealtime() - waitFrom) / 1000} s)"
            delay(1_000)
            if (SystemClock.elapsedRealtime() - waitFrom > 20 * 60_000L) {
                note("never unplugged: no result")
                running = false
                return
            }
        }
        val results = ArrayList<Pair<String, Float>>()
        for ((name, threeD) in listOf("2D idle" to false, "3D idle" to true)) {
            show3d(threeD)
            line = "$name: settling 20 s"
            delay(20_000)
            if (threeD && !mochi3d.ready) note("3D not ready: ${mochi3d.failed}")
            var sum = 0f
            var n = 0
            for (s in 1..180) {
                if (plugged()) {
                    note("plugged back in during $name: stopped")
                    running = false
                    return
                }
                sum += milliamps()
                n++
                line = "$name: ${180 - s} s left, ${"%.0f".format(sum / n)} mA so far"
                delay(1_000)
            }
            results += name to sum / n
            note("$name: %.0f mA average over %d s".format(sum / n, n))
        }
        val (a, b) = results[0].second to results[1].second
        note("3D idle uses %.0f mA more than 2D idle (%.0f%%)".format(b - a, if (a > 0f) (b - a) * 100f / a else 0f))
        line = "Done: 2D %.0f mA, 3D %.0f mA. Plug the phone back in.".format(a, b)
        running = false
    }

    companion object {
        private const val TAG = "MochiBattery"
        /** Started from adb already in this process (the lab may be reopened meanwhile). */
        @Volatile var started = false
    }
}
