package dev.sahilkashid.crashguard.alert

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import dev.sahilkashid.crashguard.MainActivity
import dev.sahilkashid.crashguard.R
import dev.sahilkashid.crashguard.driving.DrivingService

object Notifications {
    const val CHANNEL_DRIVING = "driving"
    const val CHANNEL_ALERT = "crash_alert"
    const val CHANNEL_RESULT = "alert_result"
    const val CHANNEL_WATCHER = "trip_watcher"
    const val CHANNEL_TRIP = "trip_detected"
    const val ID_DRIVING = 2001
    const val ID_ALERT = 2002
    const val ID_RESULT = 2003
    const val ID_TRIP_END = 2005
    const val ID_TRIP_TAP = 2006
    const val ID_WATCHER = 2007

    private const val ALERT_COLOR = 0xFFFF5D7A.toInt()
    private const val DRIVE_COLOR = 0xFF9CF6D6.toInt()

    fun ensureChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_DRIVING, "Driving mode", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while Crash Guard is watching for crashes."
                setShowBadge(false)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERT, "Crash alert", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Full-screen countdown after a suspected crash."
                setSound(null, null) // the app plays its own alarm on the alarm stream
                enableVibration(false)
                setBypassDnd(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_WATCHER, "Trip watcher", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Silent. Keeps auto trip detection alive while you're not driving."
                setShowBadge(false)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_TRIP, "Trip detected", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "When Android blocks Driving mode from starting by itself."
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_RESULT, "Alert result", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "What Crash Guard sent after a countdown ran out."
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
    }

    fun driving(context: Context, auto: Boolean): Notification {
        val open = PendingIntent.getActivity(
            context, 1, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            context, 2, Intent(context, DrivingService::class.java).setAction(DrivingService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(context, CHANNEL_DRIVING)
            .setSmallIcon(R.drawable.ic_stat_guard)
            .setColor(DRIVE_COLOR)
            .setContentTitle("Driving mode on")
            .setContentText(if (auto) "Auto trip · stops when you arrive" else "Watching for crashes")
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    /** The trip watcher's own notification: silent, no actions. */
    fun watcher(context: Context): Notification {
        val open = PendingIntent.getActivity(
            context, 9, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(context, CHANNEL_WATCHER)
            .setSmallIcon(R.drawable.ic_stat_guard)
            .setColor(DRIVE_COLOR)
            .setContentTitle("Watching for trips")
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(open)
            .build()
    }

    /** Android blocked a background start: one tap opens the app, which starts Driving mode. */
    fun tripDetected(context: Context, reason: String): Notification {
        val open = PendingIntent.getActivity(
            context, 10, Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_START_DRIVING, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(context, CHANNEL_TRIP)
            .setSmallIcon(R.drawable.ic_stat_guard)
            .setColor(ALERT_COLOR)
            .setContentTitle("Trip detected · tap to start Driving mode")
            .setContentText("$reason. Android blocked the automatic start.")
            .setContentIntent(open)
            .setAutoCancel(true)
            .setTimeoutAfter(30 * 60_000L)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .build()
    }

    /** Brief note after auto trip detection turns Driving mode off. */
    fun tripEnded(context: Context, reason: String): Notification {
        val open = PendingIntent.getActivity(
            context, 8, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(context, CHANNEL_DRIVING)
            .setSmallIcon(R.drawable.ic_stat_guard)
            .setColor(DRIVE_COLOR)
            .setContentTitle("Trip ended. Driving mode off")
            .setContentText(reason)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setTimeoutAfter(10 * 60_000L)
            .build()
    }

    fun alert(context: Context, dryRun: Boolean, endsAtEpochMs: Long): Notification {
        val full = PendingIntent.getActivity(
            context, 3, AlertActivity.intent(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val ok = PendingIntent.getBroadcast(
            context, 4, Intent(context, AlertActionReceiver::class.java).setAction(AlertActionReceiver.ACTION_IM_OK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(context, CHANNEL_ALERT)
            .setSmallIcon(R.drawable.ic_stat_guard)
            .setColor(ALERT_COLOR)
            .setColorized(true)
            .setContentTitle(if (dryRun) "Test crash alert" else "Crash detected?")
            .setContentText(if (dryRun) "Dry run · nothing will be sent" else "Contacts will be alerted unless you respond")
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .setWhen(endsAtEpochMs)
            .setShowWhen(true)
            .setContentIntent(full)
            .addAction(0, "I'm OK", ok)
        if (canUseFullScreenIntent(context)) builder.setFullScreenIntent(full, true)
        return builder.build()
    }

    fun result(context: Context, title: String, text: String): Notification {
        val open = PendingIntent.getActivity(
            context, 5, AlertActivity.intent(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(context, CHANNEL_RESULT)
            .setSmallIcon(R.drawable.ic_stat_guard)
            .setColor(ALERT_COLOR)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
    }

    fun chain(context: Context, title: String, text: String, running: Boolean): Notification {
        val open = PendingIntent.getActivity(
            context, 6, AlertActivity.intent(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = NotificationCompat.Builder(context, CHANNEL_RESULT)
            .setSmallIcon(R.drawable.ic_stat_guard)
            .setColor(ALERT_COLOR)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(running)
            .setAutoCancel(!running)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        if (running) {
            val stop = PendingIntent.getBroadcast(
                context, 7, Intent(context, AlertActionReceiver::class.java).setAction(AlertActionReceiver.ACTION_STOP_CALLS),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            b.addAction(0, "Stop calls", stop)
        }
        return b.build()
    }

    fun post(context: Context, id: Int, notification: Notification) {
        try {
            context.getSystemService(NotificationManager::class.java)?.notify(id, notification)
        } catch (_: SecurityException) {
            // Notifications denied; the in-app alert still runs.
        }
    }

    fun cancel(context: Context, id: Int) {
        context.getSystemService(NotificationManager::class.java)?.cancel(id)
    }

    fun canUseFullScreenIntent(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 34) return true
        return context.getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() == true
    }
}
