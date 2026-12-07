package dev.welles.notes.feature.tasks.data

import androidx.room.ConstructedBy
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.welles.notes.core.data.ContextDao
import dev.welles.notes.core.data.ContextEntity
import dev.welles.notes.core.data.LocalSetting
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.core.data.OutboxDao
import dev.welles.notes.core.data.OutboxEntry
import dev.welles.notes.core.data.RoomTransactionRunner
import dev.welles.notes.core.data.SyncStateDao
import dev.welles.notes.core.data.SyncStateEntry
import dev.welles.notes.core.data.TransactionRunner
import kotlinx.coroutines.CoroutineDispatcher
import org.koin.dsl.module

/**
 * The database of the Aufgaben apps (Android and desktop): core tables (`core_…`, the contexts hold `tasks.context`
 * rows) plus the task table. Each app keeps its own file ([FILE_NAME]).
 */
@Database(
    entities = [OutboxEntry::class, SyncStateEntry::class, LocalSetting::class, ContextEntity::class, TaskEntity::class],
    version = TasksDatabase.VERSION,
    exportSchema = true,
)
@ConstructedBy(TasksDatabaseConstructor::class)
abstract class TasksDatabase : RoomDatabase() {
    abstract fun outboxDao(): OutboxDao
    abstract fun syncStateDao(): SyncStateDao
    abstract fun localSettingsDao(): LocalSettingsDao
    abstract fun contextDao(): ContextDao
    abstract fun taskDao(): TaskDao

    companion object {
        const val VERSION = 1
        const val FILE_NAME = "tasks.db"
    }
}

@Suppress("NO_ACTUAL_FOR_EXPECT", "KotlinNoActualForExpect")
expect object TasksDatabaseConstructor : RoomDatabaseConstructor<TasksDatabase> {
    override fun initialize(): TasksDatabase
}

/** Database + DAOs. The platform provides the builder (file location). */
fun tasksDatabaseModule(builder: () -> RoomDatabase.Builder<TasksDatabase>, io: CoroutineDispatcher) = module {
    single {
        builder()
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(io)
            .build()
    }
    single { get<TasksDatabase>().outboxDao() }
    single { get<TasksDatabase>().syncStateDao() }
    single { get<TasksDatabase>().localSettingsDao() }
    single { get<TasksDatabase>().contextDao() }
    single { get<TasksDatabase>().taskDao() }
    single<TransactionRunner> { RoomTransactionRunner(get<TasksDatabase>()) }
}
