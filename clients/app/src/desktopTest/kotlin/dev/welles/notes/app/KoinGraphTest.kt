package dev.welles.notes.app

import dev.welles.notes.core.data.TransactionRunner
import dev.welles.notes.core.sync.ClientInfo
import dev.welles.notes.core.sync.CredentialStore
import dev.welles.notes.core.sync.LiveSync
import dev.welles.notes.core.sync.SyncController
import androidx.room.Room
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import dev.welles.notes.core.data.EntityActions
import dev.welles.notes.core.ui.ClientFeature
import dev.welles.notes.core.ui.ContextsViewModel
import dev.welles.notes.core.ui.SettingsSection
import dev.welles.notes.core.ui.ShellViewModel
import dev.welles.notes.core.ui.TopBarAction
import dev.welles.notes.feature.stickies.data.StickyRepository
import dev.welles.notes.feature.stickies.ui.StickiesViewModel
import dev.welles.notes.feature.stickies.ui.StickyEditorViewModel
import org.koin.dsl.koinApplication
import org.koin.dsl.module

/** The real module list resolves: a missing definition crashes the app at start, which no other test covers. */
class KoinGraphTest {
    @Test
    fun app_modules_resolve() {
        val platform = module {
            single<CredentialStore> { MemoryCredentials(null) }
            single { ClientInfo("desktop", "0") }
            single { dev.welles.notes.core.sync.ImageStore(kotlin.io.path.createTempDirectory("notes-images").toString()) }
        }
        // The real database module, in memory: the sync controller's collectors keep running after the test.
        val database = databaseModule({ Room.inMemoryDatabaseBuilder<NotesDatabase>() }, Dispatchers.IO)
        val koin = koinApplication { modules(notesModules(platform, database)) }.koin
        try {
            assertNotNull(koin.get<TransactionRunner>())
            assertNotNull(koin.get<SyncController>())
            assertNotNull(koin.get<dev.welles.notes.core.sync.ImageLoader>())
            assertNotNull(koin.get<dev.welles.notes.core.sync.LinkPreviewLoader>())
            assertNotNull(koin.get<LiveSync>())
            assertNotNull(koin.get<EntityActions>())
            assertNotNull(koin.get<StickyRepository>())
            assertNotNull(koin.get<ShellViewModel>())
            assertNotNull(koin.get<ContextsViewModel>())
            assertNotNull(koin.get<StickiesViewModel>())
            assertNotNull(koin.get<StickyEditorViewModel>())
            assertTrue(koin.getAll<ClientFeature>().isNotEmpty())
            assertTrue(koin.getAll<SettingsSection>().isNotEmpty())
            assertTrue(koin.getAll<TopBarAction>().isNotEmpty())
        } finally {
            // The database stays open: the sync controller's collectors still run on their own scope.
            koin.close()
        }
    }
}
