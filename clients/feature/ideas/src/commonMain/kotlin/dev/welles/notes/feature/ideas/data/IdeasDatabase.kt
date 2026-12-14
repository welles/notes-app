package dev.welles.notes.feature.ideas.data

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
 * The database of the Ideen app: core tables (`core_…`, the contexts hold `ideas.context` rows) plus the ideas. The
 * history is not here: it stays on the server and is read online.
 */
@Database(
    entities = [OutboxEntry::class, SyncStateEntry::class, LocalSetting::class, ContextEntity::class, IdeaEntity::class],
    version = IdeasDatabase.VERSION,
    exportSchema = true,
)
@ConstructedBy(IdeasDatabaseConstructor::class)
abstract class IdeasDatabase : RoomDatabase() {
    abstract fun outboxDao(): OutboxDao
    abstract fun syncStateDao(): SyncStateDao
    abstract fun localSettingsDao(): LocalSettingsDao
    abstract fun contextDao(): ContextDao
    abstract fun ideaDao(): IdeaDao

    companion object {
        const val VERSION = 1
        const val FILE_NAME = "ideas.db"
    }
}

@Suppress("NO_ACTUAL_FOR_EXPECT", "KotlinNoActualForExpect")
expect object IdeasDatabaseConstructor : RoomDatabaseConstructor<IdeasDatabase> {
    override fun initialize(): IdeasDatabase
}

/** Database + DAOs. The platform provides the builder (file location). */
fun ideasDatabaseModule(builder: () -> RoomDatabase.Builder<IdeasDatabase>, io: CoroutineDispatcher) = module {
    single {
        builder()
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(io)
            .build()
    }
    single { get<IdeasDatabase>().outboxDao() }
    single { get<IdeasDatabase>().syncStateDao() }
    single { get<IdeasDatabase>().localSettingsDao() }
    single { get<IdeasDatabase>().contextDao() }
    single { get<IdeasDatabase>().ideaDao() }
    single<TransactionRunner> { RoomTransactionRunner(get<IdeasDatabase>()) }
}
