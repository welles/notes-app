package dev.welles.notes.tasks.widget

import android.content.Context
import android.util.Log
import dev.welles.notes.core.android.PeriodicSyncWorker
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.core.sync.SyncObserver
import dev.welles.notes.feature.tasks.data.TaskCheckOffs
import dev.welles.notes.feature.tasks.data.TaskDao
import dev.welles.notes.tasks.SyncWorker
import dev.welles.notes.tasks.TasksApplication
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.koin.core.Koin
import org.koin.dsl.bind
import org.koin.dsl.module

private const val TAG = "TasksWidget"

/** The home-screen widget: refreshed on local changes and after every sync. */
val tasksWidgetModule = module {
    // Created at start for the watcher, but without touching the database there: a database that cannot be opened
    // (e.g. from a newer version) must lead to the startup error screen, not to a crash in Application.onCreate.
    single(createdAtStart = true) { TasksWidgetUpdater(get<Context>()).also { it.watch(getKoin()) } } bind SyncObserver::class
}

/** Own edits, sync results and context changes → refresh the widgets, throttled. Ends quietly without a database. */
@OptIn(FlowPreview::class)
private fun TasksWidgetUpdater.watch(koin: Koin) {
    val handler = CoroutineExceptionHandler { _, e -> Log.w(TAG, "Widget watcher stopped", e) }
    CoroutineScope(SupervisorJob() + Dispatchers.Default + handler).launch {
        runCatching {
            val settings = koin.get<LocalSettingsDao>()
            runCatching { removeOrphanedSettings(settings) }
            // A ticked task leaves the widget right away, not only after the debounce below, and is sent even if the
            // process is gone soon (a tap on the widget).
            koin.get<TaskCheckOffs>().onSettled = {
                updateAll()
                runCatching { PeriodicSyncWorker.syncSoon(context, SyncWorker::class.java, TasksApplication.SYNC_WORK_NAME) }
            }
            // Context names and colours show in the widget headers too.
            combine(koin.get<TaskDao>().observeChangeMarker(), koin.get<ContextRepository>().contexts) { a, b -> a to b }
                .drop(1)
                .debounce(500.milliseconds)
                .collect { updateAll() }
        }.onFailure { Log.w(TAG, "Widget watcher stopped", it) }
    }
}
