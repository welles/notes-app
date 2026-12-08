package dev.welles.notes.feature.shopping

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.welles.notes.core.data.RoomTransactionRunner
import dev.welles.notes.core.data.TransactionRunner
import dev.welles.notes.core.sync.ClientInfo
import dev.welles.notes.core.sync.CredentialStore
import dev.welles.notes.core.sync.LiveSync
import dev.welles.notes.core.sync.ServerConfig
import dev.welles.notes.core.sync.SyncController
import dev.welles.notes.core.ui.SettingsSection
import dev.welles.notes.core.ui.TopBarAction
import dev.welles.notes.core.ui.storeModule
import dev.welles.notes.core.ui.syncModule
import dev.welles.notes.feature.shopping.data.ShoppingRepository
import dev.welles.notes.feature.shopping.ui.ShoppingViewModel
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import org.koin.dsl.koinApplication
import org.koin.dsl.module

/**
 * The Einkauf app's module list without contexts (as in ShoppingApplication.appModules), with an in-memory database in
 * place of the Android one: a missing definition crashes the app at start.
 */
class ShoppingKoinGraphTest {
    @Test
    fun shopping_modules_resolve() {
        val database = module {
            single {
                Room.inMemoryDatabaseBuilder<TestShoppingDatabase>()
                    .setDriver(BundledSQLiteDriver())
                    .setQueryCoroutineContext(Dispatchers.IO)
                    .build()
            }
            single { get<TestShoppingDatabase>().outboxDao() }
            single { get<TestShoppingDatabase>().syncStateDao() }
            single { get<TestShoppingDatabase>().localSettingsDao() }
            single { get<TestShoppingDatabase>().itemDao() }
            single { get<TestShoppingDatabase>().productDao() }
            single { get<TestShoppingDatabase>().storeDao() }
            single<TransactionRunner> { RoomTransactionRunner(get<TestShoppingDatabase>()) }
        }
        val platform = module {
            single<CredentialStore> {
                object : CredentialStore {
                    override suspend fun load(): ServerConfig? = null
                    override suspend fun save(config: ServerConfig) = Unit
                    override suspend fun clear() = Unit
                }
            }
            single { ClientInfo("android-shopping", "0") }
            single { dev.welles.notes.core.sync.ImageStore(kotlin.io.path.createTempDirectory("notes-images").toString()) }
        }
        val koin = koinApplication {
            modules(platform, database, storeModule, syncModule(pullOwnTypesOnly = true), shoppingModule)
        }.koin
        try {
            assertNotNull(koin.get<ShoppingRepository>())
            assertNotNull(koin.get<ShoppingViewModel>())
            assertNotNull(koin.get<dev.welles.notes.feature.shopping.ui.ProductsViewModel>())
            assertNotNull(koin.get<dev.welles.notes.feature.shopping.data.CheckOffs>())
            assertNotNull(koin.get<SyncController>())
            assertNotNull(koin.get<dev.welles.notes.core.sync.ImageLoader>())
            assertNotNull(koin.get<LiveSync>())
            assertTrue(koin.getAll<SettingsSection>().isNotEmpty())
            assertTrue(koin.getAll<TopBarAction>().isNotEmpty())
        } finally {
            koin.close()
        }
    }
}
