package dev.welles.notes.feature.stickies.widget

import android.util.Log
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.core.sync.SyncObserver
import dev.welles.notes.feature.stickies.data.StickyDao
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
import org.koin.android.ext.koin.androidContext
import org.koin.core.Koin
import org.koin.dsl.bind
import org.koin.dsl.module

/** Android-only part of the Stickies module: home-screen widgets. */
val stickiesAndroidModule = module {
    // Created at start for the watcher, but without touching the database there: a database that cannot be opened
    // (e.g. from a newer version) must lead to the startup error screen, not to a crash in Application.onCreate.
    single(createdAtStart = true) { StickyWidgetUpdater(androidContext()).also { it.watch(getKoin()) } } bind SyncObserver::class
}

/** Local changes (own edits, sync results, context switch) → refresh widgets, throttled. Ends quietly without a database. */
@OptIn(FlowPreview::class)
private fun StickyWidgetUpdater.watch(koin: Koin) {
    val handler = CoroutineExceptionHandler { _, e -> Log.w("StickyWidgets", "Widget watcher stopped", e) }
    CoroutineScope(SupervisorJob() + Dispatchers.Default + handler).launch {
        runCatching {
            val settings = koin.get<LocalSettingsDao>()
            runCatching { removeOrphanedSettings(settings) }
            // Context names and colours show in the widget headers too.
            combine(koin.get<StickyDao>().observeChangeMarker(), settings.observe("activeContextId"), koin.get<ContextRepository>().contexts) { a, b, c -> Triple(a, b, c) }
                .drop(1)
                .debounce(500.milliseconds)
                .collect { updateAll() }
        }.onFailure { Log.w("StickyWidgets", "Widget watcher stopped", it) }
    }
}
