package dev.welles.notes.feature.checklists.data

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

/** The database of the Checklisten app: core tables (the contexts hold `checklists.context` rows) plus the checklists. */
@Database(
    entities = [
        OutboxEntry::class, SyncStateEntry::class, LocalSetting::class, ContextEntity::class,
        TemplateEntity::class, RunEntity::class, SectionEntity::class, ItemEntity::class, IconEntity::class,
    ],
    version = ChecklistsDatabase.VERSION,
    exportSchema = true,
)
@ConstructedBy(ChecklistsDatabaseConstructor::class)
abstract class ChecklistsDatabase : RoomDatabase() {
    abstract fun outboxDao(): OutboxDao
    abstract fun syncStateDao(): SyncStateDao
    abstract fun localSettingsDao(): LocalSettingsDao
    abstract fun contextDao(): ContextDao
    abstract fun templateDao(): TemplateDao
    abstract fun runDao(): RunDao
    abstract fun sectionDao(): SectionDao
    abstract fun itemDao(): ItemDao
    abstract fun iconDao(): IconDao

    companion object {
        const val VERSION = 1
        const val FILE_NAME = "checklists.db"
    }
}

@Suppress("NO_ACTUAL_FOR_EXPECT", "KotlinNoActualForExpect")
expect object ChecklistsDatabaseConstructor : RoomDatabaseConstructor<ChecklistsDatabase> {
    override fun initialize(): ChecklistsDatabase
}

/** Database + DAOs. The platform provides the builder (file location). */
fun checklistsDatabaseModule(builder: () -> RoomDatabase.Builder<ChecklistsDatabase>, io: CoroutineDispatcher) = module {
    single {
        builder()
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(io)
            .build()
    }
    single { get<ChecklistsDatabase>().outboxDao() }
    single { get<ChecklistsDatabase>().syncStateDao() }
    single { get<ChecklistsDatabase>().localSettingsDao() }
    single { get<ChecklistsDatabase>().contextDao() }
    single { get<ChecklistsDatabase>().templateDao() }
    single { get<ChecklistsDatabase>().runDao() }
    single { get<ChecklistsDatabase>().sectionDao() }
    single { get<ChecklistsDatabase>().itemDao() }
    single { get<ChecklistsDatabase>().iconDao() }
    single<TransactionRunner> { RoomTransactionRunner(get<ChecklistsDatabase>()) }
}
