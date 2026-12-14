package dev.welles.notes.ideas.widget

import android.content.Context
import android.util.Log
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.core.sync.SyncObserver
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.koin.core.Koin
import org.koin.dsl.bind
import org.koin.dsl.module

private const val TAG = "NewIdeaWidget"

/** The "Neue Idee" widget: refreshed after every sync and when contexts change. */
val newIdeaWidgetModule = module {
    // Created at start for the watcher, but without touching the database there: a database that cannot be opened
    // must lead to the startup error screen, not to a crash in Application.onCreate.
    single(createdAtStart = true) { NewIdeaWidgetUpdater(get<Context>()).also { it.watch(getKoin()) } } bind SyncObserver::class
}

@OptIn(FlowPreview::class)
private fun NewIdeaWidgetUpdater.watch(koin: Koin) {
    val handler = CoroutineExceptionHandler { _, e -> Log.w(TAG, "Widget watcher stopped", e) }
    CoroutineScope(SupervisorJob() + Dispatchers.Default + handler).launch {
        runCatching {
            runCatching { removeOrphanedSettings(koin.get<LocalSettingsDao>()) }
            koin.get<ContextRepository>().contexts.drop(1).debounce(500.milliseconds).collect { updateAll() }
        }.onFailure { Log.w(TAG, "Widget watcher stopped", it) }
    }
}
