package dev.welles.notes.app

import dev.welles.notes.core.data.TransactionRunner
import dev.welles.notes.core.sync.ClientInfo
import dev.welles.notes.core.sync.CredentialStore
import dev.welles.notes.core.sync.LiveSync
import dev.welles.notes.core.sync.SyncController
import java.nio.file.Files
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
        val dir = Files.createTempDirectory("notes-koin").toFile()
        val platform = module {
            single<CredentialStore> { MemoryCredentials(null) }
            single { ClientInfo("desktop", "0") }
        }
        val koin = koinApplication { modules(notesModules(platform, desktopDatabaseModule(dir))) }.koin
        try {
            assertNotNull(koin.get<TransactionRunner>())
            assertNotNull(koin.get<SyncController>())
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
            dir.deleteRecursively()
        }
    }
}
