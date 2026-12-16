package dev.welles.notes.shopping

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.work.WorkerParameters
import dev.welles.notes.core.android.AndroidAppSpec
import dev.welles.notes.core.android.ClientApplication
import dev.welles.notes.core.android.InstallResultReceiver
import dev.welles.notes.core.android.PeriodicSyncWorker
import dev.welles.notes.core.sync.AppChannel
import dev.welles.notes.core.ui.storeModule
import dev.welles.notes.core.ui.syncModule
import dev.welles.notes.feature.shopping.ShoppingApp
import dev.welles.notes.feature.shopping.shoppingModule
import dev.welles.notes.shopping.widget.shoppingWidgetModule
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import org.koin.core.context.GlobalContext
import org.koin.dsl.module

class ShoppingApplication : ClientApplication() {
    override val spec = AndroidAppSpec("Einkauf", "android-shopping", AppChannel("shopping", "shopping.apk"), "shopping", UpdateInstallReceiver::class.java)
    override val versionCode get() = BuildConfig.VERSION_CODE
    override val versionName: String get() = BuildConfig.VERSION_NAME
    override val debug get() = BuildConfig.DEBUG
    override val selfUpdate get() = BuildConfig.SELF_UPDATE
    override val syncWorker = SyncWorker::class.java
    override val syncWorkName = SYNC_WORK_NAME

    // No contexts: the generic store, sync of the shopping types only, the shopping module.
    override fun appModules() = listOf(
        module { single<Context> { this@ShoppingApplication.applicationContext } },
        shoppingDatabaseModule(this),
        storeModule,
        syncModule(pullOwnTypesOnly = true),
        shoppingModule,
        shoppingWidgetModule,
    )

    /** "+" in the widget: open the list with the input focused. */
    val addRequests = Channel<Unit>(Channel.CONFLATED)

    companion object {
        /** Name WorkManager stores for the scheduled sync: keep it. */
        const val SYNC_WORK_NAME = "shopping-sync"
    }

    override suspend fun openDatabase() {
        GlobalContext.get().get<ShoppingDatabase>().syncStateDao().get("cursor")
    }
}

class MainActivity : ComponentActivity() {
    private val app get() = application as ShoppingApplication

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Not again after a recreation (rotation): the intent is still the one that started the activity.
        if (savedInstanceState == null) handle(intent)
        setContent { ShoppingApp(startupError = app.startupError, addRequests = app.addRequests.receiveAsFlow()) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        // Reopened from the recent apps, the old "+" intent comes back: it is not a new request.
        val fromHistory = intent != null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (!fromHistory && intent?.getBooleanExtra(EXTRA_ADD, false) == true) app.addRequests.trySend(Unit)
        intent?.removeExtra(EXTRA_ADD)
    }

    companion object {
        const val EXTRA_ADD = "dev.welles.notes.shopping.ADD"
    }
}

/** Name stored by WorkManager for the scheduled sync: keep it. */
class SyncWorker(context: Context, params: WorkerParameters) : PeriodicSyncWorker(context, params)

/** Name the installer reports to across an update (in the manifest): keep it. */
class UpdateInstallReceiver : InstallResultReceiver()
