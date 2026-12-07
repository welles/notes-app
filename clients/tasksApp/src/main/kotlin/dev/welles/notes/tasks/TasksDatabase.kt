package dev.welles.notes.tasks

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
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
import dev.welles.notes.core.data.checkDatabaseVersion
import dev.welles.notes.feature.tasks.data.TaskDao
import dev.welles.notes.feature.tasks.data.TaskEntity
import kotlinx.coroutines.Dispatchers
import org.koin.dsl.module

/** The tasks app's own database: core tables (`core_…`, the contexts hold `tasks.context` rows) plus the task table. */
@Database(
    entities = [OutboxEntry::class, SyncStateEntry::class, LocalSetting::class, ContextEntity::class, TaskEntity::class],
    version = TasksDatabase.VERSION,
    exportSchema = true,
)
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

/** Database + DAOs. */
fun tasksDatabaseModule(context: Context) = module {
    single {
        val file = context.getDatabasePath(TasksDatabase.FILE_NAME)
        checkDatabaseVersion(file.absolutePath, TasksDatabase.VERSION)
        Room.databaseBuilder<TasksDatabase>(context.applicationContext, file.absolutePath)
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()
    }
    single { get<TasksDatabase>().outboxDao() }
    single { get<TasksDatabase>().syncStateDao() }
    single { get<TasksDatabase>().localSettingsDao() }
    single { get<TasksDatabase>().contextDao() }
    single { get<TasksDatabase>().taskDao() }
    single<TransactionRunner> { RoomTransactionRunner(get<TasksDatabase>()) }
}
