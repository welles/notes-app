package dev.welles.notes.feature.tasks.data

import androidx.room.AutoMigration
import androidx.room.ConstructedBy
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor
import androidx.room.migration.AutoMigrationSpec
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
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
 * rows) plus the tables of tasks and places. Each app keeps its own file ([FILE_NAME]).
 */
@Database(
    entities = [OutboxEntry::class, SyncStateEntry::class, LocalSetting::class, ContextEntity::class, TaskEntity::class, PlaceEntity::class],
    version = TasksDatabase.VERSION,
    exportSchema = true,
    autoMigrations = [
        AutoMigration(from = 1, to = 2, spec = TasksDatabase.DueDateBackfill::class), // tasks_task.dueDate
        AutoMigration(from = 2, to = 3, spec = TasksDatabase.InputBackfill::class), // tasks_task.input, inputPending
        AutoMigration(from = 3, to = 4), // tasks_place (reminders)
    ],
)
@ConstructedBy(TasksDatabaseConstructor::class)
abstract class TasksDatabase : RoomDatabase() {
    /** Days an older version already received (kept in the raw JSON). */
    class DueDateBackfill : AutoMigrationSpec {
        override fun onPostMigrate(connection: SQLiteConnection) = connection.execSQL(BACKFILL_DUE_DATES)
    }

    /** Quick entries an older version already received (kept in the raw JSON). */
    class InputBackfill : AutoMigrationSpec {
        override fun onPostMigrate(connection: SQLiteConnection) = connection.execSQL(BACKFILL_INPUTS)
    }

    abstract fun outboxDao(): OutboxDao
    abstract fun syncStateDao(): SyncStateDao
    abstract fun localSettingsDao(): LocalSettingsDao
    abstract fun contextDao(): ContextDao
    abstract fun taskDao(): TaskDao
    abstract fun placeDao(): PlaceDao

    companion object {
        const val VERSION = 4
        const val FILE_NAME = "tasks.db"
    }
}

/** Fills the new column from the kept JSON (a malformed or impossible day stays null, as the handler reads it). */
internal const val BACKFILL_DUE_DATES =
    "UPDATE tasks_task SET dueDate = json_extract(rawData, '$.dueDate') " +
        "WHERE json_valid(rawData) AND json_type(rawData, '$.dueDate') = 'text' AND json_extract(rawData, '$.dueDate') GLOB '[0-9][0-9][0-9][0-9]-[0-1][0-9]-[0-3][0-9]' " +
        "AND date(json_extract(rawData, '$.dueDate')) = json_extract(rawData, '$.dueDate')"

/** As [TaskHandler] reads them: a text input, pending only if `true`. */
internal const val BACKFILL_INPUTS =
    "UPDATE tasks_task SET input = json_extract(rawData, '$.input'), " +
        "inputPending = coalesce(json_type(rawData, '$.inputPending') = 'true', 0) " +
        "WHERE json_valid(rawData) AND json_type(rawData, '$.input') = 'text' AND trim(json_extract(rawData, '$.input')) <> ''"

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
    single { get<TasksDatabase>().placeDao() }
    single<TransactionRunner> { RoomTransactionRunner(get<TasksDatabase>()) }
}
