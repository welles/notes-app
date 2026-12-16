package dev.welles.notes.ideas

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
import dev.welles.notes.feature.ideas.IdeasApp
import dev.welles.notes.feature.ideas.data.IdeasContextKind
import dev.welles.notes.feature.ideas.data.IdeasDatabase
import dev.welles.notes.feature.ideas.data.ideasDatabaseModule
import dev.welles.notes.feature.ideas.ideasModule
import dev.welles.notes.feature.ideas.ui.ideaRoute
import dev.welles.notes.ideas.widget.newIdeaWidgetModule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext
import org.koin.dsl.module

class IdeasApplication : ClientApplication() {
    override val spec = AndroidAppSpec("Ideen", "android-ideas", AppChannel("ideas", "ideas.apk"), "ideas", UpdateInstallReceiver::class.java)
    override val versionCode get() = BuildConfig.VERSION_CODE
    override val versionName: String get() = BuildConfig.VERSION_NAME
    override val debug get() = BuildConfig.DEBUG
    override val selfUpdate get() = BuildConfig.SELF_UPDATE
    override val syncWorker = SyncWorker::class.java
    override val syncWorkName = SYNC_WORK_NAME

    // Own contexts (ideas.context), sync of the ideas types only, the ideas module.
    override fun appModules() = listOf(
        module { single<Context> { this@IdeasApplication.applicationContext } },
        ideasDatabaseModule(
            builder = {
                val file = getDatabasePath(IdeasDatabase.FILE_NAME)
                checkDatabaseVersion(file.absolutePath, IdeasDatabase.VERSION)
                Room.databaseBuilder<IdeasDatabase>(applicationContext, file.absolutePath)
            },
            io = Dispatchers.IO,
        ),
        coreModule(IdeasContextKind),
        syncModule(pullOwnTypesOnly = true),
        ideasModule,
        newIdeaWidgetModule,
    )

    /** The widget: the editor for a new idea. Channels: a request before the UI collects (cold start) waits. */
    val captureRequests = Channel<Unit>(Channel.CONFLATED)

    /** The widget "Idee von früher": an idea in the editor (a route of the list). */
    val navigationRequests = Channel<String>(Channel.CONFLATED)

    companion object {
        /** Name WorkManager stores for the scheduled sync: keep it. */
        const val SYNC_WORK_NAME = "ideas-sync"
    }

    override suspend fun openDatabase() {
        GlobalContext.get().get<IdeasDatabase>().contextDao().all()
    }
}

class MainActivity : ComponentActivity() {
    private val app get() = application as IdeasApplication

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Recreated (rotation, process death) or reopened from Recents: the original launch intent's widget extras must
        // not act again.
        val relaunched = savedInstanceState != null || (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        if (!relaunched) handle(intent)
        setContent { IdeasApp(
                startupError = app.startupError,
                captureRequests = app.captureRequests.receiveAsFlow(),
                navigationRequests = app.navigationRequests.receiveAsFlow(),
            ) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        val add = intent?.getBooleanExtra(EXTRA_ADD, false) == true
        val context = intent?.getStringExtra(AppIntents.EXTRA_CONTEXT)
        val open = intent?.getStringExtra(EXTRA_OPEN_IDEA)
        intent?.removeExtra(EXTRA_ADD); intent?.removeExtra(AppIntents.EXTRA_CONTEXT); intent?.removeExtra(EXTRA_OPEN_IDEA)
        lifecycleScope.launch {
            // Widget: its context first (only an existing one; Koin may be missing after a failed start), then the editor.
            if (context != null) try {
                val contexts = GlobalContext.get().get<ContextRepository>()
                if (contexts.contexts.first().any { it.id == context }) contexts.setActive(context)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
            if (add) app.captureRequests.trySend(Unit)
            open?.let { app.navigationRequests.trySend(ideaRoute(it)) }
        }
    }

    companion object {
        const val EXTRA_ADD = AppIntents.EXTRA_CAPTURE
        const val EXTRA_OPEN_IDEA = "dev.welles.notes.OPEN_IDEA"
    }
}

/** Name stored by WorkManager for the scheduled sync: keep it. */
class SyncWorker(context: Context, params: WorkerParameters) : PeriodicSyncWorker(context, params)

/** Name the installer reports to across an update (in the manifest): keep it. */
class UpdateInstallReceiver : InstallResultReceiver()
