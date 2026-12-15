package dev.welles.notes.core.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import dev.welles.notes.core.sync.LiveSync
import org.koin.core.context.GlobalContext

/**
 * Keeps the live connection ([LiveSync]) open while the app is in the background, so changes made elsewhere reach the
 * app and its widgets within seconds instead of with the next periodic sync. A foreground service needs a
 * notification: it goes to its own silent channel, which can be hidden in the system settings.
 */
class LiveSyncService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // The app could not open its database (written by a newer version): nothing to sync, and building the sync
        // objects would throw. The service still has to go to the foreground once, but stops at once: its notification
        // stays deferred (so it does not flash up) and without the summary.
        val unusable = (application as? ClientApplication)?.startupError != null
        try {
            startForeground(NOTIFICATION_ID, notification(immediate = !unusable), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } catch (_: RuntimeException) {
            // Restarted by the system while the app may not start one: the next app start or periodic sync tries again.
            stopSelf()
            return START_NOT_STICKY
        }
        if (unusable) {
            stopSelf()
            return START_NOT_STICKY
        }
        synchronized(summaryLock) {
            getSystemService(NotificationManager::class.java).notify(SUMMARY_ID, summary())
            running = true
        }
        GlobalContext.getOrNull()?.getOrNull<LiveSync>()?.start()
        return START_STICKY
    }

    /**
     * The service's own notification. [immediate]: shown together with its summary, which is an ordinary notification
     * and cannot be deferred; alone the summary would count as ungrouped and be bundled with the reminders again.
     */
    private fun notification(immediate: Boolean): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Live-Synchronisierung", NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) },
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_live_sync)
            .setContentTitle(applicationInfo.loadLabel(packageManager))
            .setContentIntent(open())
            .setOngoing(true)
            .setShowWhen(false)
            .setForegroundServiceBehavior(
                if (immediate) Notification.FOREGROUND_SERVICE_IMMEDIATE else Notification.FOREGROUND_SERVICE_DEFERRED,
            )
            // A group of its own: the system bundles an app's ungrouped notifications, and the reminders would then
            // disappear behind this one. A complete group (summary and one child) is left alone and shows as the child;
            // a summary without children or a child without one counts as ungrouped again since Android 16.
            .setGroup(GROUP)
            .build()
    }

    private fun open(): PendingIntent? = packageManager.getLaunchIntentForPackage(packageName)?.let {
        PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE)
    }

    /**
     * The summary of the notification's own group: not shown while its one child is there. An ordinary notification,
     * so it outlives a killed process; [start] takes it back when the service cannot run.
     */
    private fun summary(): Notification = Notification.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_live_sync)
        .setContentTitle(applicationInfo.loadLabel(packageManager))
        .setContentIntent(open())
        .setOngoing(true)
        .setShowWhen(false)
        .setGroup(GROUP)
        .setGroupSummary(true)
        .build()

    override fun onDestroy() {
        synchronized(summaryLock) {
            running = false
            getSystemService(NotificationManager::class.java).cancel(SUMMARY_ID)
        }
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "live-sync"
        private const val NOTIFICATION_ID = 7301
        private const val SUMMARY_ID = 7302

        /** The service runs in this process with its summary shown; false in a new process after a crash or kill. */
        private var running = false

        /** The summary's posting and the clean-up in [start] (also called by the sync worker): one after the other. */
        private val summaryLock = Any()
        private const val GROUP = "live-sync"

        /** Starts the service unless Android forbids it right now (background start); returns whether it runs. */
        fun start(context: Context): Boolean {
            val started = (context.applicationContext as? ClientApplication)?.startupError == null && try {
                context.startForegroundService(Intent(context, LiveSyncService::class.java))
                true
            } catch (_: RuntimeException) {
                // Not allowed right now (background start restrictions) – the next app start or periodic sync tries again.
                false
            }
            // Left over from a process that died without onDestroy (crash, low-memory kill): it would stand alone. Not
            // that of a service still running, whose further start is merely refused in the background.
            if (!started) {
                synchronized(summaryLock) {
                    if (!running) context.getSystemService(NotificationManager::class.java).cancel(SUMMARY_ID)
                }
            }
            return started
        }
    }
}

/** After a reboot or an update: start the live connection again without waiting for the app to be opened. */
class LiveSyncStarter : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            LiveSyncService.start(context)
        }
    }
}
