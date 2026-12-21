package dev.welles.notes.feature.checklists

import androidx.room.Room
import dev.welles.notes.core.data.CaptureTargets
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.LocalStore
import dev.welles.notes.core.model.ContextKind
import dev.welles.notes.core.sync.ClientInfo
import dev.welles.notes.core.sync.CredentialStore
import dev.welles.notes.core.sync.ServerConfig
import dev.welles.notes.core.sync.SyncController
import dev.welles.notes.core.ui.ClientFeature
import dev.welles.notes.core.ui.ShellViewModel
import dev.welles.notes.core.ui.coreModule
import dev.welles.notes.core.ui.syncModule
import dev.welles.notes.feature.checklists.data.ChecklistRepository
import dev.welles.notes.feature.checklists.data.ChecklistsContextKind
import dev.welles.notes.feature.checklists.data.ChecklistsDatabase
import dev.welles.notes.feature.checklists.data.checklistsDatabaseModule
import dev.welles.notes.feature.checklists.ui.ChecklistViewModel
import dev.welles.notes.feature.checklists.ui.ChecklistsViewModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.koin.dsl.koinApplication
import org.koin.dsl.module

/** The Checklisten app's module list (as in ChecklistsApplication.appModules), with the database in memory. */
class ChecklistsKoinGraphTest {
    @Test
    fun checklists_modules_resolve() = runTest {
        val database = checklistsDatabaseModule({ Room.inMemoryDatabaseBuilder<ChecklistsDatabase>() }, Dispatchers.IO)
        val platform = module {
            single<CredentialStore> {
                object : CredentialStore {
                    override suspend fun load(): ServerConfig? = null
                    override suspend fun save(config: ServerConfig) = Unit
                    override suspend fun clear() = Unit
                }
            }
            single { ClientInfo("android-checklists", "0") }
            single { dev.welles.notes.core.sync.ImageStore(kotlin.io.path.createTempDirectory("notes-images").toString()) }
        }
        val koin = koinApplication {
            modules(platform, database, coreModule(ChecklistsContextKind), syncModule(pullOwnTypesOnly = true), checklistsModule)
        }.koin
        try {
            assertNotNull(koin.get<ChecklistRepository>())
            assertNotNull(koin.get<ChecklistsViewModel>())
            assertNotNull(koin.get<ChecklistViewModel>())
            assertNotNull(koin.get<ShellViewModel>())
            assertNotNull(koin.get<SyncController>())
            assertEquals(ChecklistsContextKind, koin.get<ContextKind>())
            assertEquals(ChecklistsContextKind.type, koin.get<ContextRepository>().kind.type)
            assertEquals("checklists", koin.get<CaptureTargets>().default.key)
            assertEquals(listOf("checklists"), koin.getAll<ClientFeature>().map { it.key })
            assertEquals(
                setOf("checklists.context", "checklists.template", "checklists.run", "checklists.section", "checklists.item", "checklists.icon"),
                koin.get<LocalStore>().entityTypes,
            )
        } finally {
            koin.close()
        }
    }
}
