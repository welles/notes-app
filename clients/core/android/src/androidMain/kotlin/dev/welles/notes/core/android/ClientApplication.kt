package dev.welles.notes.core.android

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dev.welles.notes.core.sync.AppUpdater
import dev.welles.notes.core.sync.ClientInfo
import dev.welles.notes.core.sync.CredentialStore
import dev.welles.notes.core.sync.ImageStore
import dev.welles.notes.core.sync.LiveSync
import dev.welles.notes.core.sync.QrScanner
import dev.welles.notes.core.sync.SyncController
import dev.welles.notes.core.ui.AppUpdateSection
import dev.welles.notes.core.ui.SettingsSection
import kotlinx.coroutines.runBlocking
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin
import org.koin.core.module.Module
import org.koin.dsl.bind
import org.koin.dsl.module

/**
 * Start of every client app: Koin, self-update, the first database access (a newer schema becomes [startupError]
 * instead of a crash), background sync and the live connection (also in the background, see [LiveSyncService]).
 */
abstract class ClientApplication : Application() {
    /** Error while opening the database (e.g. written by a newer app version) – shown instead of crashing. */
    var startupError: Throwable? = null
        private set

    protected abstract val spec: AndroidAppSpec
    protected abstract val versionCode: Int
    protected abstract val versionName: String
    /** Debug builds are signed with another key: no self-update. */
    protected abstract val debug: Boolean
    /** False in the Google Play build (flavor "play"): Play updates the app and does not allow it to install its own updates. */
    protected open val selfUpdate: Boolean get() = true
    protected abstract val syncWorker: Class<out PeriodicSyncWorker>
    /** Unique name of the periodic sync in WorkManager (kept across updates). */
    protected abstract val syncWorkName: String

    /** The app's own Koin modules (database, features). */
    protected abstract fun appModules(): List<Module>

    /** Touches the database, so a newer schema fails here. */
    protected abstract suspend fun openDatabase()

    override fun onCreate() {
        super.onCreate()
        startKoin {
            androidContext(this@ClientApplication)
            modules(appModules() + platformModules())
        }
        // Self-update independent of the database: also the way out of "Update nötig".
        GlobalContext.get().getOrNull<AppUpdater>()?.let { updater ->
            ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) = updater.checkIfDue()
            })
        }
        startupError = runCatching { runBlocking { openDatabase() } }.exceptionOrNull()
        if (startupError != null) return

        val sync = GlobalContext.get().get<SyncController>()
        val live = GlobalContext.get().get<LiveSync>()
        PeriodicSyncWorker.schedule(this, syncWorker, syncWorkName)
        val lifecycle = ProcessLifecycleOwner.get().lifecycle
        // In the background a hint goes to WorkManager, which keeps the device awake until the sync is done.
        live.onBehind = {
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) sync.requestSync()
            else PeriodicSyncWorker.syncSoonOnce(this, syncWorker, syncWorkName)
        }
        // The live connection stays open in the background too, held by LiveSyncService (started here, where Android
        // allows it; after a reboot or update by LiveSyncStarter; otherwise by the periodic sync).
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                sync.requestSync()
                live.start()
                LiveSyncService.start(this@ClientApplication)
                askForBatteryExemptionOnce()
            }
        })
    }

    /** Without it Android may not restart the live connection from the background (e.g. after it ended it). */
    private fun askForBatteryExemptionOnce() {
        val power = getSystemService(PowerManager::class.java)
        if (power.isIgnoringBatteryOptimizations(packageName)) return
        val prefs = getSharedPreferences("live-sync", MODE_PRIVATE)
        if (prefs.getBoolean("asked-battery", false)) return
        runCatching {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.onSuccess { prefs.edit().putBoolean("asked-battery", true).apply() }
    }

    /** Secure credential storage, client identity, QR scanner, self-update. */
    private fun platformModules(): List<Module> = listOfNotNull(
        module {
            single<CredentialStore> { AndroidCredentialStore(get()) }
            single { ClientInfo(spec.clientPlatform, versionCode.toString()) }
            single { ImageStore(java.io.File(filesDir, "images").path) }
            single<QrScanner> { GmsQrScanner(get()) }
        },
        if (debug || !selfUpdate) null else module {
            single<AppUpdater> { AndroidAppUpdater(get(), get(), spec, versionCode, versionName) }
            single { AppUpdateSection(get()) } bind SettingsSection::class
        },
    )
}
