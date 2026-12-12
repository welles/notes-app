package dev.welles.notes.tasks.reminders

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent
import dev.welles.notes.core.android.PeriodicSyncWorker
import dev.welles.notes.core.sync.SyncController
import dev.welles.notes.feature.tasks.TaskDates
import dev.welles.notes.feature.tasks.TaskReminder
import dev.welles.notes.feature.tasks.data.TaskRepository
import dev.welles.notes.tasks.SyncWorker
import dev.welles.notes.tasks.TasksApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext

private const val TAG = "Reminders"

/** Runs [block] off the main thread while the receiver keeps the process alive; quiet without a database (Koin). */
private fun BroadcastReceiver.work(block: suspend (Reminders) -> Unit) {
    val pending = goAsync()
    CoroutineScope(Dispatchers.Default).launch {
        try {
            GlobalContext.getOrNull()?.getOrNull<Reminders>()?.let { block(it) }
        } catch (e: Exception) {
            Log.w(TAG, "Reminders failed", e)
        } finally {
            pending.finish()
        }
    }
}

/** The alarm of the next check; a reboot, an update and a changed clock or time zone check again too. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = work { reminders ->
        // Geofences do not survive a reboot (nor, to be safe, an update).
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) reminders.forgetGeofences()
        reminders.check()
    }

    companion object {
        fun alarm(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context, 0, Intent(context, ReminderReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

/** "Erledigt" (as ticking it off: a recurring task moves on) and "Später" in a notification. */
class ReminderActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(EXTRA_TASK) ?: return
        work { reminders ->
            when (intent.action) {
                DONE -> {
                    val koin = GlobalContext.get()
                    val repository = koin.get<TaskRepository>()
                    // Only the occurrence it was shown for: a recurring task ticked elsewhere meanwhile has moved on.
                    val task = repository.get(id)
                    if (task != null && !movedOn(intent.getStringExtra(EXTRA_DAY), task.dueDate, TaskDates().today)) repository.tick(id, TaskDates().today)
                    ReminderNotifier(context).cancel(id)
                    runCatching { PeriodicSyncWorker.syncSoon(context, SyncWorker::class.java, TasksApplication.SYNC_WORK_NAME) }
                        .onFailure { koin.get<SyncController>().requestSync() }
                    reminders.check()
                }
                SNOOZE -> reminders.snooze(id)
            }
        }
    }

    companion object {
        const val DONE = "dev.welles.notes.tasks.REMINDER_DONE"
        const val SNOOZE = "dev.welles.notes.tasks.REMINDER_SNOOZE"
        private const val EXTRA_TASK = "taskId"
        private const val EXTRA_DAY = "day"

        fun intent(context: Context, action: String, taskId: String, day: String?): PendingIntent = PendingIntent.getBroadcast(
            context, (action + taskId).hashCode(),
            Intent(context, ReminderActionReceiver::class.java).setAction(action).putExtra(EXTRA_TASK, taskId).putExtra(EXTRA_DAY, day),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

/** Arriving at or leaving a place (Play services geofencing): the request id of a geofence is the place's id. */
class GeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val event = GeofencingEvent.fromIntent(intent) ?: return
        if (event.hasError()) {
            Log.w(TAG, "Geofence error ${event.errorCode}")
            // E.g. location switched off: Play services dropped them. Registered anew with the check.
            work { it.forgetGeofences(); it.check() }
            return
        }
        val on = when (event.geofenceTransition) {
            Geofence.GEOFENCE_TRANSITION_ENTER -> TaskReminder.ARRIVE
            Geofence.GEOFENCE_TRANSITION_EXIT -> TaskReminder.LEAVE
            else -> return
        }
        val places = event.triggeringGeofences.orEmpty().map { it.requestId }.toSet()
        work { it.arrived(places, on) }
    }

    companion object {
        /** Mutable: Play services adds the event to it. */
        fun intent(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context, 0, Intent(context, GeofenceReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
    }
}
