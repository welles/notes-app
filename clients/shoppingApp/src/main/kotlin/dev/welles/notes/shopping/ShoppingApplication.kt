package dev.welles.notes.shopping

import android.content.Context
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
import org.koin.core.context.GlobalContext
import org.koin.dsl.module

class ShoppingApplication : ClientApplication() {
    override val spec = AndroidAppSpec("Einkauf", "android-shopping", AppChannel("shopping", "shopping.apk"), "shopping", UpdateInstallReceiver::class.java)
    override val versionCode get() = BuildConfig.VERSION_CODE
    override val versionName: String get() = BuildConfig.VERSION_NAME
    override val debug get() = BuildConfig.DEBUG
    override val syncWorker = SyncWorker::class.java
    override val syncWorkName = "shopping-sync"

    // No contexts: the generic store, sync of the shopping types only, the shopping module.
    override fun appModules() = listOf(
        module { single<Context> { this@ShoppingApplication.applicationContext } },
        shoppingDatabaseModule(this),
        storeModule,
        syncModule(pullOwnTypesOnly = true),
        shoppingModule,
    )

    override suspend fun openDatabase() {
        GlobalContext.get().get<ShoppingDatabase>().syncStateDao().get("cursor")
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { ShoppingApp(startupError = (application as ShoppingApplication).startupError) }
    }
}

/** Name stored by WorkManager for the scheduled sync: keep it. */
class SyncWorker(context: Context, params: WorkerParameters) : PeriodicSyncWorker(context, params)

/** Name the installer reports to across an update (in the manifest): keep it. */
class UpdateInstallReceiver : InstallResultReceiver()
