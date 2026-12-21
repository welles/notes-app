package dev.welles.notes.checklists

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.room.Room
import androidx.work.WorkerParameters
import dev.welles.notes.core.android.AndroidAppSpec
import dev.welles.notes.core.android.ClientApplication
import dev.welles.notes.core.android.InstallResultReceiver
import dev.welles.notes.core.android.PeriodicSyncWorker
import dev.welles.notes.core.data.checkDatabaseVersion
import dev.welles.notes.core.sync.AppChannel
import dev.welles.notes.core.ui.coreModule
import dev.welles.notes.core.ui.syncModule
import dev.welles.notes.feature.checklists.ChecklistsApp
import dev.welles.notes.feature.checklists.checklistsModule
import dev.welles.notes.feature.checklists.data.ChecklistsContextKind
import dev.welles.notes.feature.checklists.data.ChecklistsDatabase
import dev.welles.notes.feature.checklists.data.checklistsDatabaseModule
import dev.welles.notes.feature.checklists.ui.runRoute
import dev.welles.notes.checklists.widget.runWidgetModule
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.Dispatchers
import androidx.lifecycle.lifecycleScope
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.feature.checklists.data.ChecklistRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext
import org.koin.dsl.module

class ChecklistsApplication : ClientApplication() {
    override val spec = AndroidAppSpec("Checklisten", "android-checklists", AppChannel("checklists", "checklists.apk"), "checklists", UpdateInstallReceiver::class.java)
    override val versionCode get() = BuildConfig.VERSION_CODE
    override val versionName: String get() = BuildConfig.VERSION_NAME
    override val debug get() = BuildConfig.DEBUG
    override val selfUpdate get() = BuildConfig.SELF_UPDATE
    override val syncWorker = SyncWorker::class.java
    override val syncWorkName = SYNC_WORK_NAME

    // Own contexts (checklists.context), sync of the checklists types only, the checklists module.
    override fun appModules() = listOf(
        module { single<Context> { this@ChecklistsApplication.applicationContext } },
        checklistsDatabaseModule(
            builder = {
                val file = getDatabasePath(ChecklistsDatabase.FILE_NAME)
                checkDatabaseVersion(file.absolutePath, ChecklistsDatabase.VERSION)
                Room.databaseBuilder<ChecklistsDatabase>(applicationContext, file.absolutePath)
            },
            io = Dispatchers.IO,
        ),
        coreModule(ChecklistsContextKind),
        syncModule(pullOwnTypesOnly = true),
        checklistsModule,
        runWidgetModule,
    )

    /** The widget: a run to open (a route). A request before the UI collects (cold start) waits. */
    val navigationRequests = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.CONFLATED)

    companion object {
        /** Name WorkManager stores for the scheduled sync: keep it. */
        const val SYNC_WORK_NAME = "checklists-sync"
    }

    override suspend fun openDatabase() {
        GlobalContext.get().get<ChecklistsDatabase>().contextDao().all()
    }
}

class MainActivity : ComponentActivity() {
    private val app get() = application as ChecklistsApplication

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Recreated (rotation, process death) or reopened from Recents: the launch intent must not act again.
        val relaunched = savedInstanceState != null || (intent.flags and android.content.Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        if (!relaunched) handle(intent)
        setContent { ChecklistsApp(startupError = app.startupError, navigationRequests = app.navigationRequests.receiveAsFlow()) }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    /** From the widget: open a run. */
    private fun handle(intent: android.content.Intent?) {
        val run = intent?.getStringExtra(EXTRA_OPEN_RUN) ?: return
        intent.removeExtra(EXTRA_OPEN_RUN)
        lifecycleScope.launch {
            // A run of another context (the widget keeps its run when the app switches): the app goes there first, so
            // "back" leads to the run's own list. Only an existing context; Koin may be missing after a failed start.
            try {
                val koin = GlobalContext.get()
                val contextId = koin.get<ChecklistRepository>().run(run)?.contextId
                val contexts = koin.get<ContextRepository>()
                if (contextId != null && contexts.contexts.first().any { it.id == contextId }) contexts.setActive(contextId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
            app.navigationRequests.trySend(runRoute(run))
        }
    }

    companion object {
        const val EXTRA_OPEN_RUN = "dev.welles.notes.OPEN_RUN"
    }
}

/** Name stored by WorkManager for the scheduled sync: keep it. */
class SyncWorker(context: Context, params: WorkerParameters) : PeriodicSyncWorker(context, params)

/** Name the installer reports to across an update (in the manifest): keep it. */
class UpdateInstallReceiver : InstallResultReceiver()
