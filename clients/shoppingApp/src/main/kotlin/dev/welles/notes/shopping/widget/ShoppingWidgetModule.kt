package dev.welles.notes.shopping.widget

import android.content.Context
import android.util.Log
import dev.welles.notes.core.android.PeriodicSyncWorker
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.core.sync.SyncObserver
import dev.welles.notes.feature.shopping.data.CheckOffs
import dev.welles.notes.feature.shopping.data.ShoppingRepository
import dev.welles.notes.shopping.ShoppingApplication
import dev.welles.notes.shopping.SyncWorker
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

private const val TAG = "ShoppingWidget"

/** The home-screen widget: refreshed on local changes and after every sync. */
val shoppingWidgetModule = module {
    // Created at start for the watcher, but without touching the database there: a database that cannot be opened
    // (e.g. from a newer version) must lead to the startup error screen, not to a crash in Application.onCreate.
    single(createdAtStart = true) { ShoppingWidgetUpdater(get<Context>()).also { it.watch(getKoin()) } } bind SyncObserver::class
}

/** Own edits and sync results → refresh the widgets, throttled. Ends quietly if the database is unavailable. */
@OptIn(FlowPreview::class)
private fun ShoppingWidgetUpdater.watch(koin: Koin) {
    val handler = CoroutineExceptionHandler { _, e -> Log.w(TAG, "Widget watcher stopped", e) }
    CoroutineScope(SupervisorJob() + Dispatchers.Default + handler).launch {
        runCatching {
            val settings = koin.get<LocalSettingsDao>()
            runCatching { removeOrphanedSettings(settings) }
            // An item put away leaves the widget right away, not only after the debounce below, and is sent even if
            // the process is gone soon (a tap on the widget).
            koin.get<CheckOffs>().onPutAway = {
                updateAll()
                runCatching { PeriodicSyncWorker.syncSoon(context, SyncWorker::class.java, ShoppingApplication.SYNC_WORK_NAME) }
            }
            koin.get<ShoppingRepository>().changes().drop(1).debounce(500.milliseconds).collect { updateAll() }
        }.onFailure { Log.w(TAG, "Widget watcher stopped", it) }
    }
}
