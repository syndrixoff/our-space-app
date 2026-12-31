package app.pocketcalc.call

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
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
        callOver(this)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val ACTION_HANG_UP = "hang-up"

        /** Where a call's voice may go besides the earpiece, best first: whatever you're wearing. */
        private val HEADSETS = listOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID,
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        )

        private var focus: AudioFocusRequest? = null
        private var nearEar: PowerManager.WakeLock? = null

        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, CallService::class.java)) }
        }

        /**
         * The call connected: route audio as a voice call (echo cancelling) to a headset you're wearing or else the
         * earpiece, pause music and the like, and turn the screen off at your ear so a cheek can't press Hang up.
         */
        @Synchronized
        fun inCall(context: Context) {
            val audio = context.getSystemService(AudioManager::class.java)
            audio.mode = AudioManager.MODE_IN_COMMUNICATION
            if (focus == null) {
                focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .build()
                    .also { runCatching { audio.requestAudioFocus(it) } }
            }
            route(context, speaker = false)
        }

        @Synchronized
        fun speaker(context: Context, on: Boolean) = route(context, on)

        /** Whether the voice goes to something you're wearing. */
        fun headset(context: Context): Boolean =
            context.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in HEADSETS }

        @Suppress("DEPRECATION")
        private fun route(context: Context, speaker: Boolean) {
            val audio = context.getSystemService(AudioManager::class.java)
            // Android 12+ routes calls by device; the old speakerphone switch doesn't always take there.
            if (Build.VERSION.SDK_INT >= 31) {
                val devices = audio.availableCommunicationDevices
                val wanted = if (speaker) {
                    devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                } else {
                    HEADSETS.firstNotNullOfOrNull { type -> devices.firstOrNull { it.type == type } }
                        ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
                }
                val routed = wanted != null && runCatching { audio.setCommunicationDevice(wanted) }.getOrDefault(false)
                if (!routed) runCatching { audio.clearCommunicationDevice() }
            } else {
                audio.isSpeakerphoneOn = speaker
            }
            // The screen goes dark only when the phone is held to the ear.
            screenOffNearEar(context, on = !speaker)
        }

        private fun screenOffNearEar(context: Context, on: Boolean) {
            if (!on) {
                nearEar?.let { if (it.isHeld) it.release() }
                nearEar = null
                return
            }
            if (nearEar != null) return
            val power = context.getSystemService(PowerManager::class.java)
            if (!power.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) return
            nearEar = power.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "calc:near").apply {
                setReferenceCounted(false)
                acquire(MAX_CALL_MS)
            }
        }

        /**
         * The call is over: sound back to normal, music may play again, the screen stays on near a face. Also from
         * [Calls] itself, for when this service couldn't start (then it isn't there to stop).
         */
        @Synchronized
        @Suppress("DEPRECATION")
        fun callOver(context: Context) {
            screenOffNearEar(context, on = false)
            val audio = context.getSystemService(AudioManager::class.java)
            if (Build.VERSION.SDK_INT >= 31) runCatching { audio.clearCommunicationDevice() } else audio.isSpeakerphoneOn = false
            audio.mode = AudioManager.MODE_NORMAL
            focus?.let { runCatching { audio.abandonAudioFocusRequest(it) } }
            focus = null
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, CallService::class.java))
        }

        /** A safety net for the screen-off lock: a call never runs this long. */
        private const val MAX_CALL_MS = 6 * 60 * 60_000L
    }
}
