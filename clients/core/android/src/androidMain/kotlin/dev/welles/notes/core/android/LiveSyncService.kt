package dev.welles.notes.core.android

import android.app.ForegroundServiceStartNotAllowedException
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
        } catch (_: ForegroundServiceStartNotAllowedException) {
            // Restarted by the system while the app may not start one: the next app start or periodic sync tries again.
            stopSelf()
            return START_NOT_STICKY
        }
        // Koin is missing when the app failed to start (newer database).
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
            .build()
    }

    companion object {
        private const val CHANNEL = "live-sync"
        private const val NOTIFICATION_ID = 7301

        /** Starts the service unless Android forbids it right now (background start); returns whether it runs. */
        fun start(context: Context): Boolean = try {
            context.startForegroundService(Intent(context, LiveSyncService::class.java))
            true
        } catch (_: ForegroundServiceStartNotAllowedException) {
            false
        } catch (_: IllegalStateException) {
            false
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
