package dev.welles.notes.core.android

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.welles.notes.core.sync.SyncController
import java.util.concurrent.TimeUnit
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * Periodic background sync (every 15 min, only with network). WorkManager stores the worker's class name, so each app
 * subclasses this under a name that never changes and schedules that.
 */
abstract class PeriodicSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params), KoinComponent {
    private val controller: SyncController by inject()

    override suspend fun doWork(): Result {
        // The live connection may have been ended by the system; start it again where Android allows it.
        LiveSyncService.start(applicationContext)
        return if (controller.syncNow()) Result.success() else Result.retry()
    }

    companion object {
        fun schedule(context: Context, worker: Class<out PeriodicSyncWorker>, name: String) {
            val request = PeriodicWorkRequest.Builder(worker, 15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(name, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        /**
         * One sync as soon as there is network, also when the process ends meanwhile (e.g. after a widget tap).
         * Appended to one that is running, so a change made during it is sent too; pending ones merge.
         */
        fun syncSoon(context: Context, worker: Class<out PeriodicSyncWorker>, name: String) {
            val request = OneTimeWorkRequest.Builder(worker)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("$name-now", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
    }
}
