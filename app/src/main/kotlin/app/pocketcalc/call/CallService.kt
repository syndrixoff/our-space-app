package app.pocketcalc.call

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import app.pocketcalc.background.Alerts

/**
 * Keeps a call going when you leave the app (which locks it): the microphone may only be used in
 * the background by a service with a visible notification, here with a Hang up button.
 */
class CallService : Service() {
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_HANG_UP) {
            Calls.hangUp()
            return START_NOT_STICKY
        }
        Alerts.channels(this)
        val notification = Alerts.inCall(this, PendingIntent.getService(
            this, 1, Intent(this, CallService::class.java).setAction(ACTION_HANG_UP), PendingIntent.FLAG_IMMUTABLE,
        ))
        val started = runCatching {
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(Alerts.CALL_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(Alerts.CALL_ID, notification)
            }
        }.isSuccess
        if (!started) stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        getSystemService(AudioManager::class.java).apply {
            @Suppress("DEPRECATION")
            isSpeakerphoneOn = false
            mode = AudioManager.MODE_NORMAL
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val ACTION_HANG_UP = "hang-up"

        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, CallService::class.java)) }
        }

        /** The call connected: route audio as a voice call (earpiece, echo cancelling). */
        fun inCall(context: Context) {
            context.getSystemService(AudioManager::class.java).mode = AudioManager.MODE_IN_COMMUNICATION
        }

        @Suppress("DEPRECATION")
        fun speaker(context: Context, on: Boolean) {
            context.getSystemService(AudioManager::class.java).isSpeakerphoneOn = on
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, CallService::class.java))
        }
    }
}
