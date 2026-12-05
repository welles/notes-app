package dev.welles.notes.shopping.widget

import android.content.Context
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.core.sync.SyncObserver
import dev.welles.notes.feature.shopping.data.ShoppingRepository
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.koin.dsl.bind
import org.koin.dsl.module

/** The home-screen widget: refreshed on local changes and after every sync. */
val shoppingWidgetModule = module {
    single(createdAtStart = true) { ShoppingWidgetUpdater(get<Context>()).also { it.watch(get(), get()) } } bind SyncObserver::class
}

/** Own edits and sync results → refresh the widgets, throttled. */
@OptIn(FlowPreview::class)
private fun ShoppingWidgetUpdater.watch(repository: ShoppingRepository, settings: LocalSettingsDao) {
    CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
        runCatching { removeOrphanedSettings(settings) }
        repository.changes().drop(1).debounce(500.milliseconds).collect { updateAll() }
    }
}
