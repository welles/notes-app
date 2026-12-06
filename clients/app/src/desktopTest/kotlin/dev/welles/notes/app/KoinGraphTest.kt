package dev.welles.notes.app

import dev.welles.notes.core.data.TransactionRunner
import dev.welles.notes.core.sync.ClientInfo
import dev.welles.notes.core.sync.CredentialStore
import dev.welles.notes.core.sync.LiveSync
import dev.welles.notes.core.sync.SyncController
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertNotNull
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
        } finally {
            koin.get<NotesDatabase>().close()
            koin.close()
            dir.deleteRecursively()
        }
    }
}
