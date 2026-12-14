package dev.welles.notes.feature.ideas

import androidx.room.Room
import dev.welles.notes.core.data.CaptureTargets
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.LocalStore
import dev.welles.notes.core.model.ContextKind
import dev.welles.notes.core.sync.ClientInfo
import dev.welles.notes.core.sync.CredentialStore
import dev.welles.notes.core.sync.ServerCalls
import dev.welles.notes.core.sync.ServerConfig
import dev.welles.notes.core.sync.SyncController
import dev.welles.notes.core.ui.ClientFeature
import dev.welles.notes.core.ui.ShellViewModel
import dev.welles.notes.core.ui.coreModule
import dev.welles.notes.core.ui.syncModule
import dev.welles.notes.feature.ideas.data.IdeaHistory
import dev.welles.notes.feature.ideas.data.IdeaRepository
import dev.welles.notes.feature.ideas.data.IdeasContextKind
import dev.welles.notes.feature.ideas.data.IdeasDatabase
import dev.welles.notes.feature.ideas.data.ideasDatabaseModule
import dev.welles.notes.feature.ideas.ui.IdeaEditorViewModel
import dev.welles.notes.feature.ideas.ui.IdeasViewModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.koin.dsl.koinApplication
import org.koin.dsl.module

/**
 * The Ideen app's module list (as in IdeasApplication.appModules, without the Android widget), with the database in
 * memory: a missing definition crashes the app at start.
 */
class IdeasKoinGraphTest {
    @Test
    fun ideas_modules_resolve() = runTest {
        val database = ideasDatabaseModule({ Room.inMemoryDatabaseBuilder<IdeasDatabase>() }, Dispatchers.IO)
        val platform = module {
            single<CredentialStore> {
                object : CredentialStore {
                    override suspend fun load(): ServerConfig? = null
                    override suspend fun save(config: ServerConfig) = Unit
                    override suspend fun clear() = Unit
                }
            }
            single { ClientInfo("android-ideas", "0") }
            single { dev.welles.notes.core.sync.ImageStore(kotlin.io.path.createTempDirectory("notes-images").toString()) }
        }
        val koin = koinApplication {
            modules(platform, database, coreModule(IdeasContextKind), syncModule(pullOwnTypesOnly = true), ideasModule)
        }.koin
        try {
            assertNotNull(koin.get<IdeaRepository>())
            assertNotNull(koin.get<IdeaAssistant>())
            assertNotNull(koin.get<IdeasViewModel>())
            assertNotNull(koin.get<IdeaEditorViewModel>())
            assertNotNull(koin.get<ShellViewModel>())
            assertNotNull(koin.get<SyncController>())
            assertEquals(IdeasContextKind, koin.get<ContextKind>())
            assertEquals(IdeasContextKind.type, koin.get<ContextRepository>().kind.type)
            assertEquals("ideas", koin.get<CaptureTargets>().default.key)
            assertEquals(listOf("ideas"), koin.getAll<ClientFeature>().map { it.key })
            assertEquals(setOf("ideas.idea", "ideas.context"), koin.get<LocalStore>().entityTypes)
            // Not connected: the history says so instead of failing somewhere else.
            assertFailsWith<ServerCalls.NotConnected> { koin.get<IdeaHistory>().revisions("x") }
        } finally {
            koin.close()
        }
    }
}
