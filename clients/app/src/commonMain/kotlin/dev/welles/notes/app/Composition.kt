package dev.welles.notes.app

import androidx.compose.runtime.Composable
import androidx.room.RoomDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.welles.notes.core.data.RoomTransactionRunner
import dev.welles.notes.core.data.TransactionRunner
import dev.welles.notes.core.ui.NotesShell
import dev.welles.notes.core.ui.NotesTheme
import dev.welles.notes.core.ui.StartupErrorScreen
import dev.welles.notes.core.ui.coreModule
import dev.welles.notes.core.ui.syncModule
import dev.welles.notes.feature.stickies.stickiesModule
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.koin.core.module.Module
import org.koin.dsl.module

/** Database + DAOs. The platform provides the builder (file location). */
fun databaseModule(builder: () -> RoomDatabase.Builder<NotesDatabase>, io: CoroutineDispatcher) = module {
    single {
        builder()
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(io)
            .build()
    }
    single { get<NotesDatabase>().outboxDao() }
    single { get<NotesDatabase>().syncStateDao() }
    single { get<NotesDatabase>().localSettingsDao() }
    single { get<NotesDatabase>().contextDao() }
    single { get<NotesDatabase>().stickyDao() }
    single<TransactionRunner> { RoomTransactionRunner(get<NotesDatabase>()) }
}

/** All modules of the app. A new feature module adds its Koin module here (docs/adding-a-module.md). */
fun notesModules(platform: Module, database: Module, extra: List<Module> = emptyList()): List<Module> =
    listOf(platform, database, coreModule, syncModule, stickiesModule) + extra

@Composable
fun NotesApp(
    startupError: Throwable? = null,
    captureRequests: Flow<Unit> = emptyFlow(),
    navigationRequests: Flow<String> = emptyFlow(),
) {
    NotesTheme {
        if (startupError != null) StartupErrorScreen(startupError, "Stickies")
        else NotesShell(captureRequests, navigationRequests)
    }
}
