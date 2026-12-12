package dev.welles.notes.tasks.desktop

import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.LocalStore
import dev.welles.notes.core.desktop.DesktopDirs
import dev.welles.notes.core.model.ContextKind
import dev.welles.notes.core.sync.ClientInfo
import dev.welles.notes.core.sync.CredentialStore
import dev.welles.notes.core.sync.LiveSync
import dev.welles.notes.core.sync.SyncController
import dev.welles.notes.core.ui.ClientFeature
import dev.welles.notes.core.ui.ContextsViewModel
import dev.welles.notes.core.ui.SettingsSection
import dev.welles.notes.core.ui.ShellViewModel
import dev.welles.notes.feature.tasks.data.TaskRepository
import dev.welles.notes.feature.tasks.data.TasksContextKind
import dev.welles.notes.feature.tasks.data.TasksDatabase
import dev.welles.notes.feature.tasks.ui.DoneViewModel
import dev.welles.notes.feature.tasks.ui.TaskEditorViewModel
import dev.welles.notes.feature.tasks.ui.TasksViewModel
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.koin.dsl.koinApplication

class TasksDesktopTest {
    /** Nothing may point at Stickies' directories, keyring entry, socket or server platform. */
    @Test
    fun own_identity() {
        val spec = TasksDesktop
        assertEquals("notes-tasks", spec.id)
        assertEquals("notes-tasks", spec.wmClass)
        assertEquals("notes-tasks.sock", spec.socketName)
        assertEquals("desktop-tasks", spec.clientPlatform)
        assertEquals(listOf("application", "dev.welles.notes.tasks", "key", "server"), spec.secretAttributes)
        assertEquals("Aufgaben (https://n.example)", spec.secretLabel("https://n.example"))
        val dirs = DesktopDirs.of(spec.id, env = { mapOf("XDG_DATA_HOME" to "/d", "XDG_CONFIG_HOME" to "/c")[it] }, home = "/h")
        assertEquals(File("/d/notes-tasks"), dirs.data)
        assertEquals(File("/c/notes-tasks"), dirs.config)
        assertNotNull(TasksDesktop::class.java.getResourceAsStream(spec.iconResource), "icon ${spec.iconResource}")
    }

    /** The desktop app's module list with its real database file: a missing definition crashes the app at start. */
    @Test
    fun modules_resolve() {
        val root = Files.createTempDirectory("tasks-desktop").toFile()
        val dirs = DesktopDirs(File(root, "data"), File(root, "config")).create()
        val koin = koinApplication { modules(tasksDesktopModules(TasksDesktop, dirs) {}) }.koin
        try {
            runBlocking { koin.get<TasksDatabase>().contextDao().all() }
            assertTrue(File(dirs.data, "tasks.db").exists())
            assertEquals(ClientInfo("desktop-tasks", koin.get<ClientInfo>().version), koin.get<ClientInfo>())
            assertNotNull(koin.get<CredentialStore>())
            assertNotNull(koin.get<TaskRepository>())
            assertNotNull(koin.get<TasksViewModel>())
            assertNotNull(koin.get<TaskEditorViewModel>())
            assertNotNull(koin.get<DoneViewModel>())
            assertNotNull(koin.get<ShellViewModel>())
            assertNotNull(koin.get<ContextsViewModel>())
            assertNotNull(koin.get<SyncController>())
            assertNotNull(koin.get<LiveSync>())
            assertEquals(TasksContextKind, koin.get<ContextKind>())
            assertEquals(TasksContextKind.type, koin.get<ContextRepository>().kind.type)
            assertEquals(listOf("tasks"), koin.getAll<ClientFeature>().map { it.key })
            assertEquals(setOf("tasks.task", "tasks.context", "tasks.place"), koin.get<LocalStore>().entityTypes)
            // Connection (sync), App, Beenden.
            assertTrue(koin.getAll<SettingsSection>().map { it.key }.containsAll(listOf("quit")))
            assertTrue(koin.getAll<SettingsSection>().size >= 3)
        } finally {
            koin.get<TasksDatabase>().close()
            koin.close()
            root.deleteRecursively()
        }
    }
}
