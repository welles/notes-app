package dev.welles.notes.core.android

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dev.welles.notes.core.sync.AppUpdater
import dev.welles.notes.core.sync.ClientInfo
import dev.welles.notes.core.sync.CredentialStore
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
 * instead of a crash), background sync and the live connection while in the foreground.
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
    protected abstract val syncWorker: Class<out PeriodicSyncWorker>
    /** Unique name of the periodic sync in WorkManager (kept across updates). */
    protected abstract val syncWorkName: String
    /** Platform name the server checks the minimum version against (`Notes__MinClientVersion__<platform>`). */
    protected open val clientPlatform: String = "android"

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
        // Foreground: sync now and keep the live connection; background: only WorkManager.
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                sync.requestSync()
                live.start()
            }
            override fun onStop(owner: LifecycleOwner) = live.stop()
        })
    }

    /** Secure credential storage, client identity, QR scanner, self-update. */
    private fun platformModules(): List<Module> = listOfNotNull(
        module {
            single<CredentialStore> { AndroidCredentialStore(get()) }
            single { ClientInfo(clientPlatform, versionCode.toString()) }
            single<QrScanner> { GmsQrScanner(get()) }
        },
        if (debug) null else module {
            single<AppUpdater> { AndroidAppUpdater(get(), get(), spec, versionCode, versionName) }
            single { AppUpdateSection(get()) } bind SettingsSection::class
        },
    )
}
