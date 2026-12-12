package dev.welles.notes.tasks.reminders

import android.content.Context
import android.util.Log
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.core.ui.SettingsSection
import dev.welles.notes.feature.tasks.data.PlaceDao
import dev.welles.notes.feature.tasks.data.TaskDao
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.koin.core.Koin
import org.koin.dsl.bind
import org.koin.dsl.module

private const val TAG = "Reminders"

/** Reminders on this device: the notifications, their settings, and a watcher that checks after every change. */
val remindersModule = module {
    single { Reminders(get<Context>(), get(), get(), get()) }
    single { RemindersSection(get()) } bind SettingsSection::class
    // Created at start for the watcher, without touching the database there (see the widget's watcher).
    single(createdAtStart = true) { ReminderWatcher().also { it.watch(getKoin()) } }
}

class ReminderWatcher

/**
 * Tasks (own edits, sync, the AI moving a day), places and the morning time → check, a moment later. The first value
 * counts too: a check when the process starts (e.g. after an update the alarm is gone). Ends quietly without a database.
 */
@OptIn(FlowPreview::class)
private fun ReminderWatcher.watch(koin: Koin) {
    val handler = CoroutineExceptionHandler { _, e -> Log.w(TAG, "Reminder watcher stopped", e) }
    CoroutineScope(SupervisorJob() + Dispatchers.Default + handler).launch {
        runCatching {
            val reminders = koin.get<Reminders>()
            // Play services drops geofences in several cases (location switched off, its data cleared): a new process
            // registers them anew.
            reminders.forgetGeofences()
            // Distinct: Room queries emit again on any write to their table, also one that changes nothing here.
            combine(
                koin.get<TaskDao>().observeChangeMarker().distinctUntilChanged(),
                koin.get<PlaceDao>().observeAll().distinctUntilChanged(),
                koin.get<LocalSettingsDao>().observe(Reminders.KEY_MORNING).distinctUntilChanged(),
            ) { a, b, c -> Triple(a, b, c) }
                .debounce(1.seconds)
                .collect { runCatching { reminders.check() }.onFailure { Log.w(TAG, "Check failed", it) } }
        }.onFailure { Log.w(TAG, "Reminder watcher stopped", it) }
    }
}
