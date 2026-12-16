package dev.welles.notes.android

import dev.welles.notes.app.NotesDatabase
import dev.welles.notes.app.androidDatabaseModule
import dev.welles.notes.app.androidPlatformModule
import dev.welles.notes.app.notesModules
import dev.welles.notes.core.android.AndroidAppSpec
import dev.welles.notes.core.android.ClientApplication
import dev.welles.notes.core.sync.AppChannel
import dev.welles.notes.feature.stickies.widget.stickiesAndroidModule
import kotlinx.coroutines.channels.Channel
import org.koin.core.context.GlobalContext

class NotesApplication : ClientApplication() {
    /** Requests from outside the UI (widget "+", widget tap on a sticky). */
    // Channels, not shared flows: a request sent before the UI collects (cold start from a widget) waits for it.
    val captureRequests = Channel<Unit>(Channel.CONFLATED)
    val navigationRequests = Channel<String>(Channel.BUFFERED)

    override val spec = AndroidAppSpec("Stickies", "android", AppChannel("stickies", "stickies.apk"), "stickies", UpdateInstallReceiver::class.java)
    override val versionCode get() = BuildConfig.VERSION_CODE
    override val versionName: String get() = BuildConfig.VERSION_NAME
    override val debug get() = BuildConfig.DEBUG
    override val selfUpdate get() = BuildConfig.SELF_UPDATE
    override val syncWorker = SyncWorker::class.java
    override val syncWorkName = "notes-sync"

    override fun appModules() =
        notesModules(androidPlatformModule(this), androidDatabaseModule(this), listOf(stickiesAndroidModule))

    override suspend fun openDatabase() {
        GlobalContext.get().get<NotesDatabase>().contextDao().all()
    }
}
