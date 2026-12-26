package app.pocketcalc.together

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/**
 * "Thinking of you": one tap sends your partner a heartbeat they feel in their pocket. No text, no
 * notification, nothing on the lock screen: just two soft beats, twice.
 */
object Touches {
    private val _received = MutableSharedFlow<Long>(extraBufferCapacity = 4)
    /** Your partner's touches as they arrive, for the hearts on screen while the app is open. */
    val received: SharedFlow<Long> = _received

    fun arrived(context: Context) {
        heartbeat(context)
        _received.tryEmit(System.currentTimeMillis())
    }

    private fun heartbeat(context: Context) {
        val vibrator = if (Build.VERSION.SDK_INT >= 31) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        } ?: return
        if (!vibrator.hasVibrator()) return
        // lub-dub ... lub-dub
        val timings = longArrayOf(0, 70, 110, 90, 520, 70, 110, 90)
        val amplitudes = intArrayOf(0, 200, 0, 140, 0, 200, 0, 140)
        runCatching {
            vibrator.vibrate(
                if (vibrator.hasAmplitudeControl()) VibrationEffect.createWaveform(timings, amplitudes, -1)
                else VibrationEffect.createWaveform(timings, -1),
            )
        }
    }
}
