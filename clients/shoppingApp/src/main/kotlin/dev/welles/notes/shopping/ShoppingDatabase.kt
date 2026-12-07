package dev.welles.notes.shopping

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.DeleteColumn
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.AutoMigrationSpec
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import dev.welles.notes.feature.shopping.data.BACKFILL_PRODUCT_ICONS
import dev.welles.notes.feature.shopping.data.DROP_EMOJI_FROM_RAW_DATA
import dev.welles.notes.core.data.LocalSetting
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.core.data.OutboxDao
import dev.welles.notes.core.data.OutboxEntry
import dev.welles.notes.core.data.RoomTransactionRunner
import dev.welles.notes.core.data.SyncStateDao
import dev.welles.notes.core.data.SyncStateEntry
import dev.welles.notes.core.data.TransactionRunner
import dev.welles.notes.core.data.checkDatabaseVersion
import dev.welles.notes.feature.shopping.data.ShoppingItemDao
import dev.welles.notes.feature.shopping.data.ShoppingItemEntity
import dev.welles.notes.feature.shopping.data.ShoppingProductDao
import dev.welles.notes.feature.shopping.data.ShoppingProductEntity
import dev.welles.notes.feature.shopping.data.ShoppingStoreDao
import dev.welles.notes.feature.shopping.data.ShoppingStoreEntity
import kotlinx.coroutines.Dispatchers
import org.koin.dsl.module

/** The shopping app's own database: core tables (`core_…`) plus the shopping tables. No contexts. */
@Database(
    entities = [
        OutboxEntry::class, SyncStateEntry::class, LocalSetting::class,
        ShoppingItemEntity::class, ShoppingProductEntity::class, ShoppingStoreEntity::class,
    ],
    version = ShoppingDatabase.VERSION,
    exportSchema = true,
    autoMigrations = [
        AutoMigration(from = 1, to = 2, spec = ShoppingDatabase.IconBackfill::class), // shopping_product.icon
        AutoMigration(from = 2, to = 3, spec = ShoppingDatabase.DropEmoji::class), // no more emoji
    ],
)
abstract class ShoppingDatabase : RoomDatabase() {
    /** Icons the old version already received (see [BACKFILL_PRODUCT_ICONS]). */
    class IconBackfill : AutoMigrationSpec {
        override fun onPostMigrate(connection: SQLiteConnection) = connection.execSQL(BACKFILL_PRODUCT_ICONS)
    }

    /** The emoji gave way to the icons: the columns go, and the field out of the kept JSON ([DROP_EMOJI_FROM_RAW_DATA]). */
    @DeleteColumn.Entries(DeleteColumn(tableName = "shopping_item", columnName = "emoji"), DeleteColumn(tableName = "shopping_product", columnName = "emoji"))
    class DropEmoji : AutoMigrationSpec {
        override fun onPostMigrate(connection: SQLiteConnection) = DROP_EMOJI_FROM_RAW_DATA.forEach(connection::execSQL)
    }

    abstract fun outboxDao(): OutboxDao
    abstract fun syncStateDao(): SyncStateDao
    abstract fun localSettingsDao(): LocalSettingsDao
    abstract fun itemDao(): ShoppingItemDao
    abstract fun productDao(): ShoppingProductDao
    abstract fun storeDao(): ShoppingStoreDao

    companion object {
        const val VERSION = 3
        const val FILE_NAME = "shopping.db"
    }
}

/** Database + DAOs. */
fun shoppingDatabaseModule(context: Context) = module {
    single {
        val file = context.getDatabasePath(ShoppingDatabase.FILE_NAME)
        checkDatabaseVersion(file.absolutePath, ShoppingDatabase.VERSION)
        Room.databaseBuilder<ShoppingDatabase>(context.applicationContext, file.absolutePath)
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()
    }
    single { get<ShoppingDatabase>().outboxDao() }
    single { get<ShoppingDatabase>().syncStateDao() }
    single { get<ShoppingDatabase>().localSettingsDao() }
    single { get<ShoppingDatabase>().itemDao() }
    single { get<ShoppingDatabase>().productDao() }
    single { get<ShoppingDatabase>().storeDao() }
    single<TransactionRunner> { RoomTransactionRunner(get<ShoppingDatabase>()) }
}
