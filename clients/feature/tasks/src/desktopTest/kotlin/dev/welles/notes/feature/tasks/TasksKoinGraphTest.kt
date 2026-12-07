package dev.welles.notes.feature.tasks

import dev.welles.notes.core.data.CaptureTargets
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.LocalStore
import dev.welles.notes.core.data.RoomTransactionRunner
import dev.welles.notes.core.data.TransactionRunner
import dev.welles.notes.core.model.ContextKind
import dev.welles.notes.core.sync.ClientInfo
import dev.welles.notes.core.sync.CredentialStore
import dev.welles.notes.core.sync.LiveSync
import dev.welles.notes.core.sync.ServerConfig
import dev.welles.notes.core.sync.SyncController
import dev.welles.notes.core.ui.ClientFeature
import dev.welles.notes.core.ui.ContextsViewModel
import dev.welles.notes.core.ui.SettingsSection
import dev.welles.notes.core.ui.ShellViewModel
import dev.welles.notes.core.ui.TopBarAction
import dev.welles.notes.core.ui.coreModule
import dev.welles.notes.core.ui.syncModule
import dev.welles.notes.feature.tasks.data.TaskCheckOffs
import dev.welles.notes.feature.tasks.data.TaskRepository
import dev.welles.notes.feature.tasks.data.TasksContextKind
import dev.welles.notes.feature.tasks.ui.DoneViewModel
import dev.welles.notes.feature.tasks.ui.TaskEditorViewModel
import dev.welles.notes.feature.tasks.ui.TasksViewModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.koin.dsl.koinApplication
import org.koin.dsl.module

/**
 * The Aufgaben app's module list (as in TasksApplication.appModules, without the Android widget), with an in-memory
 * database in place of the Android one: a missing definition crashes the app at start.
 */
class TasksKoinGraphTest {
    @Test
    fun tasks_modules_resolve() {
        val database = module {
            single { testTasksDatabase() }
            single { get<TestTasksDatabase>().outboxDao() }
            single { get<TestTasksDatabase>().syncStateDao() }
            single { get<TestTasksDatabase>().localSettingsDao() }
            single { get<TestTasksDatabase>().contextDao() }
            single { get<TestTasksDatabase>().taskDao() }
            single<TransactionRunner> { RoomTransactionRunner(get<TestTasksDatabase>()) }
        }
        val platform = module {
            single<CredentialStore> {
                object : CredentialStore {
                    override suspend fun load(): ServerConfig? = null
                    override suspend fun save(config: ServerConfig) = Unit
                    override suspend fun clear() = Unit
                }
            }
            single { ClientInfo("android-tasks", "0") }
        }
        val koin = koinApplication {
            modules(platform, database, coreModule(TasksContextKind), syncModule(pullOwnTypesOnly = true), tasksModule)
        }.koin
        try {
            assertNotNull(koin.get<TaskRepository>())
            assertNotNull(koin.get<TaskCheckOffs>())
            assertNotNull(koin.get<TaskAssistant>())
            assertNotNull(koin.get<TasksViewModel>())
            assertNotNull(koin.get<TaskEditorViewModel>())
            assertNotNull(koin.get<DoneViewModel>())
            assertNotNull(koin.get<ShellViewModel>())
            assertNotNull(koin.get<ContextsViewModel>())
            assertNotNull(koin.get<SyncController>())
            assertNotNull(koin.get<LiveSync>())
            assertEquals(TasksContextKind, koin.get<ContextKind>())
            assertEquals(TasksContextKind.type, koin.get<ContextRepository>().kind.type)
            // The shell needs a capture target for "Neu" and quick capture, and the feature for its routes.
            assertEquals("tasks", koin.get<CaptureTargets>().default.key)
            assertEquals(listOf("tasks"), koin.getAll<ClientFeature>().map { it.key })
            // Only the own types are pulled: tasks and their contexts.
            assertEquals(setOf("tasks.task", "tasks.context"), koin.get<LocalStore>().entityTypes)
            assertTrue(koin.getAll<SettingsSection>().isNotEmpty())
            assertTrue(koin.getAll<TopBarAction>().isNotEmpty())
        } finally {
            koin.close()
        }
    }
}
