package dev.welles.notes.checklists.widget

import android.content.Context
import android.util.Log
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.core.data.ContextRepository
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import dev.welles.notes.core.sync.SyncObserver
import dev.welles.notes.feature.checklists.data.ChecklistRepository
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.koin.core.Koin
import org.koin.dsl.bind
import org.koin.dsl.module

private const val TAG = "RunWidget"

/** The home-screen widget "Lauf": refreshed on local changes and after every sync. */
val runWidgetModule = module {
    // Created at start for the watcher, but without touching the database there: a database that cannot be opened must
    // lead to the startup error screen, not to a crash in Application.onCreate.
    single(createdAtStart = true) { RunWidgetUpdater(get<Context>()).also { it.watch(getKoin()) } } bind SyncObserver::class
}

/** Own edits (ticks in the app, new runs) → refresh the widgets, throttled. Ends quietly if the database is unavailable. */
@OptIn(FlowPreview::class)
private fun RunWidgetUpdater.watch(koin: Koin) {
    val handler = CoroutineExceptionHandler { _, e -> Log.w(TAG, "Widget watcher stopped", e) }
    CoroutineScope(SupervisorJob() + Dispatchers.Default + handler).launch {
        runCatching {
            runCatching { removeOrphanedSettings(koin.get<LocalSettingsDao>()) }
            // Also the app's active context: a widget without a run lists the runs of that context.
            val active = koin.get<ContextRepository>().active.map { it?.id }
            combine(koin.get<ChecklistRepository>().changes(), active) { c, a -> c to a }.distinctUntilChanged().drop(1).debounce(500.milliseconds).collect { updateAll() }
        }.onFailure { Log.w(TAG, "Widget watcher stopped", it) }
    }
}
