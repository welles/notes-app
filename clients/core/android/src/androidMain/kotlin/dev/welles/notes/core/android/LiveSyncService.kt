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
        try {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            getSystemService(NotificationManager::class.java).notify(SUMMARY_ID, summary())
        } catch (_: RuntimeException) {
            // Restarted by the system while the app may not start one: the next app start or periodic sync tries again.
            stopSelf()
            return START_NOT_STICKY
        }
        // The app could not open its database (written by a newer version): nothing to sync, and building the sync
        // objects would throw.
        if ((application as? ClientApplication)?.startupError != null) {
            stopSelf()
            return START_NOT_STICKY
        }
        GlobalContext.getOrNull()?.getOrNull<LiveSync>()?.start()
        return START_STICKY
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Live-Synchronisierung", NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) },
        )
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE)
        }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_live_sync)
            .setContentTitle(applicationInfo.loadLabel(packageManager))
            .setContentIntent(open)
            .setOngoing(true)
            .setShowWhen(false)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_DEFERRED)
            // A group of its own: the system bundles an app's ungrouped notifications, and the reminders would then
            // disappear behind this one. A complete group (summary and one child) is left alone and shows as the child;
            // a summary without children or a child without one counts as ungrouped again since Android 16.
            .setGroup(GROUP)
            .build()
    }

    /** The summary of the notification's own group: not shown while its one child is there. */
    private fun summary(): Notification = Notification.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_live_sync)
        .setContentTitle(applicationInfo.loadLabel(packageManager))
        .setOngoing(true)
        .setShowWhen(false)
        .setGroup(GROUP)
        .setGroupSummary(true)
        .build()

    override fun onDestroy() {
        getSystemService(NotificationManager::class.java).cancel(SUMMARY_ID)
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "live-sync"
        private const val NOTIFICATION_ID = 7301
        private const val SUMMARY_ID = 7302
        private const val GROUP = "live-sync"

        /** Starts the service unless Android forbids it right now (background start); returns whether it runs. */
        fun start(context: Context): Boolean {
            if ((context.applicationContext as? ClientApplication)?.startupError != null) return false
            return try {
                context.startForegroundService(Intent(context, LiveSyncService::class.java))
                true
            } catch (_: RuntimeException) {
                // Not allowed right now (background start restrictions) – the next app start or periodic sync tries again.
                false
            }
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
