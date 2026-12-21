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
import kotlinx.coroutines.Dispatchers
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
    )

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
        setContent { ChecklistsApp(startupError = app.startupError) }
    }
}

/** Name stored by WorkManager for the scheduled sync: keep it. */
class SyncWorker(context: Context, params: WorkerParameters) : PeriodicSyncWorker(context, params)

/** Name the installer reports to across an update (in the manifest): keep it. */
class UpdateInstallReceiver : InstallResultReceiver()
