package app.pocketcalc.background

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import app.pocketcalc.data.Session
import java.util.concurrent.Executors

/**
 * Keeps your partner's messages arriving while the app is closed. There is no push server: the
 * phone itself stays reachable over Tor, as in Crypto Pigeon, and only while the vault is unlocked.
 * Full Lock or a restart stops it; until the passphrase is entered again, the partner's phone keeps
 * its messages queued and retries.
 */
class DeliveryService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    private val idleChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // Out of deep sleep: send anything queued now instead of waiting for the next retry.
            if (!getSystemService(PowerManager::class.java).isDeviceIdleMode) Session.running()?.nudge()
        }
    }

    override fun onCreate() {
        super.onCreate()
        Alerts.channels(this)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(Alerts.RUNNING_ID, Alerts.running(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
        } else {
            startForeground(Alerts.RUNNING_ID, Alerts.running(this))
        }
        ContextCompat.registerReceiver(this, idleChanges, IntentFilter(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Session.isUnlocked) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        Wake.lease(this, STARTUP_LEASE_MILLIS)
        worker.execute { runCatching { Session.messenger(this) } }
        // Not sticky: if Android ends the process, the key is gone and there is nothing to restart.
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf(startId)
    }

    override fun onDestroy() {
        unregisterReceiver(idleChanges)
        worker.shutdownNow()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val STARTUP_LEASE_MILLIS = 120_000L

        /** Call while the app is on screen: Android only lets visible apps start it. */
        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, DeliveryService::class.java)) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, DeliveryService::class.java))
        }
    }
}
