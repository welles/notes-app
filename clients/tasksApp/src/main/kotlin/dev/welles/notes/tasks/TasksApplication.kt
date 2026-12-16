package dev.welles.notes.tasks

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import androidx.room.Room
import androidx.work.WorkerParameters
import dev.welles.notes.core.android.AndroidAppSpec
import dev.welles.notes.core.android.ClientApplication
import dev.welles.notes.core.android.InstallResultReceiver
import dev.welles.notes.core.android.PeriodicSyncWorker
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.checkDatabaseVersion
import dev.welles.notes.core.sync.AppChannel
import dev.welles.notes.core.ui.AppIntents
import dev.welles.notes.core.ui.coreModule
import dev.welles.notes.core.ui.syncModule
import dev.welles.notes.core.ui.NotesTheme
import dev.welles.notes.feature.tasks.TasksApp
import dev.welles.notes.feature.tasks.data.TasksContextKind
import dev.welles.notes.feature.tasks.data.TasksDatabase
import dev.welles.notes.feature.tasks.data.tasksDatabaseModule
import dev.welles.notes.feature.tasks.tasksModule
import dev.welles.notes.feature.tasks.TaskOpenRequests
import dev.welles.notes.feature.tasks.TaskViewSettings
import dev.welles.notes.feature.tasks.PlaceLocator
import dev.welles.notes.feature.tasks.ui.ROUTE_TASKS
import dev.welles.notes.tasks.widget.tasksWidgetModule
import dev.welles.notes.tasks.reminders.remindersModule
import dev.welles.notes.tasks.reminders.ReminderPermissionPrompts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext
import org.koin.dsl.module

class TasksApplication : ClientApplication() {
    override val spec = AndroidAppSpec("Aufgaben", "android-tasks", AppChannel("tasks", "tasks.apk"), "tasks", UpdateInstallReceiver::class.java)
    override val versionCode get() = BuildConfig.VERSION_CODE
    override val versionName: String get() = BuildConfig.VERSION_NAME
    override val debug get() = BuildConfig.DEBUG
    override val selfUpdate get() = BuildConfig.SELF_UPDATE
    override val syncWorker = SyncWorker::class.java
    override val syncWorkName = SYNC_WORK_NAME

    // Own contexts (tasks.context), sync of the tasks types only, the tasks module.
    override fun appModules() = listOf(
        module {
            single<Context> { this@TasksApplication.applicationContext }
            single<PlaceLocator> { AndroidPlaceLocator(get()) }
        },
        tasksDatabaseModule(
            builder = {
                val file = getDatabasePath(TasksDatabase.FILE_NAME)
                checkDatabaseVersion(file.absolutePath, TasksDatabase.VERSION)
                Room.databaseBuilder<TasksDatabase>(applicationContext, file.absolutePath)
            },
            io = Dispatchers.IO,
        ),
        coreModule(TasksContextKind),
        syncModule(pullOwnTypesOnly = true),
        tasksModule,
        tasksWidgetModule,
        remindersModule,
    )

    /** "+" in the widget: the editor for a new task. Channels: a request before the UI collects (cold start) waits. */
    val captureRequests = Channel<Unit>(Channel.CONFLATED)
    val navigationRequests = Channel<String>(Channel.BUFFERED)

    companion object {
        /** Name WorkManager stores for the scheduled sync: keep it. */
        const val SYNC_WORK_NAME = "tasks-sync"
    }

    override suspend fun openDatabase() {
        GlobalContext.get().get<TasksDatabase>().contextDao().all()
    }
}

class MainActivity : ComponentActivity() {
    private val app get() = application as TasksApplication

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Recreated (rotation, process death) or reopened from Recents: the system hands back the original launch
        // intent, whose widget extras must not act again (e.g. switch the context a second time).
        val relaunched = savedInstanceState != null || (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        if (!relaunched) handle(intent)
        setContent {
            TasksApp(
                startupError = app.startupError,
                captureRequests = app.captureRequests.receiveAsFlow(),
                navigationRequests = app.navigationRequests.receiveAsFlow(),
            )
            // Notifications and location, asked when reminders are first used (not without a database).
            if (app.startupError == null) NotesTheme { ReminderPermissionPrompts() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        val add = intent?.getBooleanExtra(EXTRA_ADD, false) == true
        val context = intent?.getStringExtra(AppIntents.EXTRA_CONTEXT)
        val open = intent?.getStringExtra(EXTRA_OPEN_TASK)
        val today = intent?.getBooleanExtra(EXTRA_TODAY, false) == true
        intent?.removeExtra(EXTRA_ADD); intent?.removeExtra(AppIntents.EXTRA_CONTEXT); intent?.removeExtra(EXTRA_OPEN_TASK); intent?.removeExtra(EXTRA_TODAY)
        lifecycleScope.launch {
            // Widget: show (and add to) its context. Only an existing one; Koin may be missing after a failed start.
            var activated: String? = null
            if (context != null) try {
                val contexts = GlobalContext.get().get<ContextRepository>()
                if (contexts.contexts.first().any { it.id == context }) {
                    contexts.setActive(context)
                    activated = context
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
            // A widget showing "Heute": the app's list of that context with "Heute" on too (sorting and grouping stay as
            // set in the app). Only turned on: a widget without the filter leaves the app's choice alone. Only for the
            // widget's own context: if it is gone (a widget not yet refreshed), no other context gets the filter.
            // With "+" the new task's editor then starts on today (it reads the filter); the list is not reset there, as
            // that would close the editor again.
            if (today && activated != null) try {
                val views = GlobalContext.get().get<TaskViewSettings>()
                val view = views.get(activated)
                if (!view.todayOnly) views.save(activated, view.copy(todayOnly = true))
                if (!add) app.navigationRequests.trySend(ROUTE_TASKS)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
            if (add) app.captureRequests.trySend(Unit)
            // A task tapped in the widget: the list (starting over there), its editor over it. Koin may be missing.
            if (open != null) runCatching { GlobalContext.get().get<TaskOpenRequests>() }.getOrNull()?.let {
                app.navigationRequests.trySend(ROUTE_TASKS)
                it.open(open)
            }
        }
    }

    companion object {
        const val EXTRA_ADD = AppIntents.EXTRA_CAPTURE
        const val EXTRA_OPEN_TASK = "dev.welles.notes.tasks.OPEN_TASK"
        const val EXTRA_TODAY = "dev.welles.notes.tasks.TODAY"
    }
}

/** Name stored by WorkManager for the scheduled sync: keep it. */
class SyncWorker(context: Context, params: WorkerParameters) : PeriodicSyncWorker(context, params)

/** Name the installer reports to across an update (in the manifest): keep it. */
class UpdateInstallReceiver : InstallResultReceiver()
