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
import androidx.work.WorkInfo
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
         * Appended to the chain, so a change made during a running sync is sent too.
         */
        fun syncSoon(context: Context, worker: Class<out PeriodicSyncWorker>, name: String) {
            WorkManager.getInstance(context).enqueueUniqueWork("$name-now", ExistingWorkPolicy.APPEND_OR_REPLACE, request(worker))
        }

        /**
         * [syncSoon] for a live hint, in a chain of its own ("-live"), so it never cancels or waits behind a widget's
         * sync: skipped while one is still waiting to run (it pulls the hinted change too), appended to a running one,
         * and replacing one that sits in retry backoff (failed before; its next try may be hours away).
         */
        fun syncSoonOnce(context: Context, worker: Class<out PeriodicSyncWorker>, name: String) {
            val manager = WorkManager.getInstance(context)
            val infos = runCatching { manager.getWorkInfosForUniqueWork("$name-live").get() }.getOrDefault(emptyList())
            val running = infos.any { it.state == WorkInfo.State.RUNNING }
            val enqueued = infos.filter { it.state == WorkInfo.State.ENQUEUED }
            val policy = when {
                !running && enqueued.isNotEmpty() && enqueued.all { it.runAttemptCount > 0 } -> ExistingWorkPolicy.REPLACE
                infos.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED } -> return
                else -> ExistingWorkPolicy.APPEND_OR_REPLACE
            }
            manager.enqueueUniqueWork("$name-live", policy, request(worker))
        }

        private fun request(worker: Class<out PeriodicSyncWorker>) = OneTimeWorkRequest.Builder(worker)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
    }
}
