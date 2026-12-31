package app.pocketcalc.background

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.content.ContextCompat
import app.pocketcalc.pet.BrainDownload
import app.pocketcalc.pet.Why

/**
 * Keeps a big download going when its screen is left: Mochi's models (BrainDownload does the work). A data-sync
 * foreground service, as Android 14 requires for one, with a notification in disguise ("Syncing", nothing else).
 * Not sticky: it needs the vault unlocked (the bytes come through Tor), so after the app ends it carries on the next
 * time her screen opens, from where it stopped.
 */
class FetchService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var worker: Thread? = null
    private var percentShown = -1
    private var destroyed = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Alerts.channels(this)
        // Always go foreground first, as Android requires of a service started this way, even if it stops right after.
        val started = runCatching {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(Alerts.SYNC_ID, Alerts.syncing(this, 0), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(Alerts.SYNC_ID, Alerts.syncing(this, 0))
            }
        }.isSuccess
        if (!started) {
            if (worker?.isAlive != true) BrainDownload.couldntStart(this)
            stopSelf()
            return START_NOT_STICKY
        }
        // A thread that's still finishing the last download starts the next one itself (below).
        if (worker?.isAlive != true) startWorker()
        return START_NOT_STICKY
    }

    private fun startWorker() {
        percentShown = -1
        worker = Thread({
            BrainDownload.work(this, ::show)
            // Asked again just as it ended: go on with that one; otherwise done.
            main.post { if (!destroyed && BrainDownload.isRunning) startWorker() else stopSelf() }
        }, "fetch").apply { start() }
    }

    /** The bar in the notification, redrawn only when the whole percent changes. */
    private fun show(percent: Int) {
        if (percent == percentShown) return
        percentShown = percent
        if (Alerts.allowed(this)) getSystemService(NotificationManager::class.java).notify(Alerts.SYNC_ID, Alerts.syncing(this, percent))
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Data sync gets 6 hours a day on Android 15: it stops, keeping what came, and carries on later.
        BrainDownload.pause(Why.TIME_LIMIT)
        stopSelf()
    }

    override fun onDestroy() {
        destroyed = true
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        /** Call while the app is on screen: Android only lets visible apps start it. False if it couldn't. */
        fun start(context: Context): Boolean =
            runCatching { ContextCompat.startForegroundService(context, Intent(context, FetchService::class.java)) }.isSuccess
    }
}
