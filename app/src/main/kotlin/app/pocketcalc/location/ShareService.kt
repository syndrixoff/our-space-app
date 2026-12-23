package app.pocketcalc.location

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationListenerCompat
import app.pocketcalc.background.Alerts
import app.pocketcalc.data.Session
import java.util.concurrent.Executors

/**
 * Live location sharing: started only by the owner, always for a set time, with a notification and a
 * Stop button the whole time. Positions go to the partner end-to-end encrypted, like messages. When
 * it stops (Stop, time up, Full Lock), the partner's phone is told to forget the location.
 */
class ShareService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val sender = Executors.newSingleThreadExecutor()
    private var last: Location? = null
    private var lastSentAt = 0L
    private var lastSent: Location? = null
    private var listening = false
    private val listener = LocationListenerCompat(::onPosition)
    private val heartbeat = object : Runnable {
        // Standing still sends nothing new, so repeat the last position now and then: "still here", and the battery.
        override fun run() {
            last?.let(::send)
            main.postDelayed(this, HEARTBEAT_MS)
        }
    }
    private val timeUp = Runnable { stopSelf() }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val end = intent?.getLongExtra(EXTRA_UNTIL, 0L) ?: 0L
        Alerts.channels(this)
        val notification = Alerts.sharing(this, end, PendingIntent.getService(
            this, 0, Intent(this, ShareService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        ))
        // Always go foreground first, as Android requires of a service started this way, even if it stops right after.
        val started = runCatching {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(Alerts.SHARING_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            } else {
                startForeground(Alerts.SHARING_ID, notification)
            }
        }.isSuccess
        if (!started || !Session.isUnlocked || end <= System.currentTimeMillis() || !Positions.allowed(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        until = end
        if (!listening) {
            listening = Positions.listen(this, INTERVAL_MS, MIN_METERS, ContextCompat.getMainExecutor(this), listener)
            Positions.lastKnown(this)?.let(::onPosition)
            main.postDelayed(heartbeat, HEARTBEAT_MS)
        }
        main.removeCallbacks(timeUp)
        main.postDelayed(timeUp, end - System.currentTimeMillis())
        return START_NOT_STICKY
    }

    private fun onPosition(position: Location) {
        last = position
        val previous = lastSent
        val sinceLast = SystemClock.elapsedRealtime() - lastSentAt
        // Small moves are sent at most every few seconds; staying put is covered by the heartbeat.
        if (previous != null && sinceLast < MIN_GAP_MS && previous.distanceTo(position) < MIN_METERS) return
        send(position)
    }

    private fun send(position: Location) {
        lastSent = position
        lastSentAt = SystemClock.elapsedRealtime()
        val battery = Positions.battery(this)
        val end = until
        sender.execute {
            runCatching { Session.running()?.sendLocation(position.latitude, position.longitude, position.accuracy, battery, end) }
        }
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        val wasSharing = until != 0L
        if (listening) Positions.stop(this, listener)
        until = 0L
        // Queued after any last position, so the partner's phone ends up forgetting it.
        if (wasSharing) sender.execute { runCatching { Session.running()?.stopLocation() } }
        sender.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val ACTION_STOP = "stop"
        private const val EXTRA_UNTIL = "until"
        private const val INTERVAL_MS = 10_000L
        private const val MIN_GAP_MS = 5_000L
        private const val MIN_METERS = 10f
        private const val HEARTBEAT_MS = 60_000L

        /** When this phone's sharing ends (wall clock, ms); 0 when not sharing. */
        @Volatile var until = 0L
            private set

        val sharing: Boolean get() = until > System.currentTimeMillis()

        /** Call while the app is on screen, with the location permission granted. */
        fun start(context: Context, forMillis: Long) {
            val intent = Intent(context, ShareService::class.java).putExtra(EXTRA_UNTIL, System.currentTimeMillis() + forMillis)
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ShareService::class.java))
        }
    }
}
