package app.pocketcalc.background

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.text.format.DateFormat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.pocketcalc.R
import app.pocketcalc.call.CallState
import app.pocketcalc.call.Calls
import app.pocketcalc.chat.ChatOptions
import app.pocketcalc.disguise.Disguise
import app.pocketcalc.disguise.Hints
import java.util.Date

/**
 * The only notifications this app shows, worded and drawn as its disguise: never a name, never
 * message text. Tapping one opens the disguise, so the secret code is still needed.
 */
object Alerts {
    const val RUNNING_ID = 1
    private const val UPDATE_ID = 2
    const val SHARING_ID = 3
    private const val SOS_ID = 4
    private const val RING_ID = 5
    const val CALL_ID = 6
    const val SYNC_ID = 7
    private const val CALLS = "calls"
    private const val IN_CALL = "in-call"
    private const val RUNNING = "running"
    private const val UPDATES = "updates"
    private const val LOCATION = "location"
    private const val URGENT = "urgent"

    /** True while the chat is on screen: nothing to alert about then. */
    @Volatile var chatOnScreen = false

    fun channels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(RUNNING, context.getString(R.string.channel_running), NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) },
        )
        manager.createNotificationChannel(
            NotificationChannel(UPDATES, context.getString(R.string.channel_updates), NotificationManager.IMPORTANCE_DEFAULT).apply { setShowBadge(false) },
        )
        manager.createNotificationChannel(
            NotificationChannel(LOCATION, context.getString(R.string.channel_location), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
        )
        manager.createNotificationChannel(
            NotificationChannel(CALLS, context.getString(R.string.channel_calls), NotificationManager.IMPORTANCE_HIGH).apply {
                setShowBadge(false)
                enableVibration(true)
                setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
                )
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(IN_CALL, context.getString(R.string.channel_in_call), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
        )
        // An SOS must be heard: alarm sound and a long vibration.
        manager.createNotificationChannel(
            NotificationChannel(URGENT, context.getString(R.string.channel_urgent), NotificationManager.IMPORTANCE_HIGH).apply {
                setShowBadge(false)
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 700, 300, 700, 300, 700, 300, 700)
                setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
                )
            },
        )
    }

    /** The quiet, collapsed notification Android requires while delivery runs in the background. */
    fun running(context: Context): Notification {
        val disguise = Disguise.current(context)
        return NotificationCompat.Builder(context, RUNNING)
            .setSmallIcon(disguise.statusIcon)
            .setContentTitle(context.getString(disguise.label))
            .setContentText(context.getString(R.string.alert_running))
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setContentIntent(open(context, disguise))
            .build()
    }

    /**
     * Shown while a big download runs in the background (the pet's brain): the same quiet look as [running], saying
     * only "Syncing", with a bar. Never what it is or how big.
     */
    fun syncing(context: Context, percent: Int): Notification {
        val disguise = Disguise.current(context)
        return NotificationCompat.Builder(context, RUNNING)
            .setSmallIcon(disguise.statusIcon)
            .setContentTitle(context.getString(disguise.label))
            .setContentText(context.getString(R.string.alert_syncing))
            .setProgress(100, percent, false)
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setContentIntent(open(context, disguise))
            .build()
    }

    /** A message arrived while the chat wasn't on screen. */
    fun messageArrived(context: Context) {
        if (chatOnScreen && ChatOptions.chimes && Calls.state.value == CallState.Idle) Chime.play()
        if (chatOnScreen || !allowed(context)) return
        val disguise = Disguise.current(context)
        // Several messages in a row are one alert: it keeps its line until it's opened or swiped away.
        val shown = context.getSystemService(NotificationManager::class.java).activeNotifications.firstOrNull { it.id == UPDATE_ID }
            ?.notification?.extras?.getCharSequence(Notification.EXTRA_TEXT)
        val notification = NotificationCompat.Builder(context, UPDATES)
            .setSmallIcon(disguise.statusIcon)
            .setContentTitle(context.getString(disguise.label))
            .setContentText(shown ?: Hints.next(context, disguise))
            .setAutoCancel(true)
            // The text gives nothing away, and "contents hidden" on a calculator would.
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(open(context, disguise))
            .build()
        context.getSystemService(NotificationManager::class.java).notify(UPDATE_ID, notification)
    }

    /** Shown the whole time this phone shares its location, with a Stop button. */
    fun sharing(context: Context, until: Long, stop: PendingIntent): Notification {
        val disguise = Disguise.current(context)
        return NotificationCompat.Builder(context, LOCATION)
            .setSmallIcon(disguise.statusIcon)
            .setContentTitle(context.getString(disguise.label))
            .setContentText(context.getString(R.string.alert_sharing, DateFormat.getTimeFormat(context).format(Date(until))))
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(open(context, disguise))
            .addAction(0, context.getString(R.string.alert_stop), stop)
            .build()
    }

    /** The partner sent an SOS: loud, even while the chat is open. */
    fun sos(context: Context) {
        if (!allowed(context)) return
        channels(context)
        val disguise = Disguise.current(context)
        val notification = NotificationCompat.Builder(context, URGENT)
            .setSmallIcon(disguise.statusIcon)
            .setContentTitle(context.getString(disguise.label))
            .setContentText(context.getString(R.string.alert_urgent))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(open(context, disguise))
            .build()
        context.getSystemService(NotificationManager::class.java).notify(SOS_ID, notification)
    }

    /** The partner is calling: rings until answered, declined or missed (insistent = repeats the ringtone). Never says it's a call. */
    fun incomingCall(context: Context) {
        if (!allowed(context)) return
        channels(context)
        val disguise = Disguise.current(context)
        val notification = NotificationCompat.Builder(context, CALLS)
            .setSmallIcon(disguise.statusIcon)
            .setContentTitle(context.getString(disguise.label))
            .setContentText(Hints.ringing(disguise))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setOngoing(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(open(context, disguise))
            .build()
        notification.flags = notification.flags or Notification.FLAG_INSISTENT
        context.getSystemService(NotificationManager::class.java).notify(RING_ID, notification)
    }

    fun cancelCall(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(RING_ID)
    }

    /** Shown while a call is on, with a Hang up button. */
    fun inCall(context: Context, hangUp: PendingIntent): Notification {
        val disguise = Disguise.current(context)
        return NotificationCompat.Builder(context, IN_CALL)
            .setSmallIcon(disguise.statusIcon)
            .setContentTitle(context.getString(disguise.label))
            .setContentText(Hints.during(disguise))
            .setOngoing(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(open(context, disguise))
            .addAction(0, context.getString(R.string.alert_stop), hangUp)
            .build()
    }

    fun clear(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(UPDATE_ID)
    }

    /** Permission granted (Android 13+) and notifications not switched off for this app. */
    fun allowed(context: Context): Boolean =
        (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            NotificationManagerCompat.from(context).areNotificationsEnabled()

    private fun open(context: Context, disguise: Disguise): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(disguise.component(context))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}
