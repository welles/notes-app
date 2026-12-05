package dev.welles.notes.android

import android.content.Context
import androidx.work.WorkerParameters
import dev.welles.notes.core.android.PeriodicSyncWorker

/** Name stored by WorkManager for the scheduled sync: keep it. */
class SyncWorker(context: Context, params: WorkerParameters) : PeriodicSyncWorker(context, params)
