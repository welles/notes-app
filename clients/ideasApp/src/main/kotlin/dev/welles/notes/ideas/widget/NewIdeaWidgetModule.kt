package dev.welles.notes.ideas.widget

import android.content.Context
import android.util.Log
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.core.sync.SyncObserver
import dev.welles.notes.feature.ideas.data.IdeaRepository
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.core.Koin
import org.koin.dsl.bind
import org.koin.dsl.module

private const val TAG = "NewIdeaWidget"

/** The app's widgets: refreshed after every sync and when contexts or ideas change. */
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
            // Of the ideas only what the widgets show: typing in the text of a titled idea redraws nothing.
            val ideas = koin.get<IdeaRepository>().observeAll()
                .map { all -> all.filter { !it.archived }.map { listOf(it.id, it.contextId, it.displayTitle, it.icon) }.toSet() }
                .distinctUntilChanged()
            combine(koin.get<ContextRepository>().contexts, ideas) { a, b -> a to b }.drop(1).debounce(500.milliseconds).collect { updateAll() }
        }.onFailure { Log.w(TAG, "Widget watcher stopped", it) }
    }
}
