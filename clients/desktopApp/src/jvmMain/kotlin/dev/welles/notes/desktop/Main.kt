package dev.welles.notes.desktop

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.window.application
import dev.welles.notes.app.NotesApp
import dev.welles.notes.app.NotesDatabase
import dev.welles.notes.app.desktopDatabaseModule
import dev.welles.notes.app.notesModules
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.EntityActions
import dev.welles.notes.core.desktop.DesktopAppSpec
import dev.welles.notes.core.desktop.DesktopMainWindow
import dev.welles.notes.core.desktop.SingleInstance
import dev.welles.notes.core.desktop.AppTray
import dev.welles.notes.core.desktop.TrayMenuItem
import dev.welles.notes.core.desktop.desktopPlatformModule
import dev.welles.notes.core.desktop.setWmClass
import dev.welles.notes.core.ui.preloadSystemFonts
import dev.welles.notes.core.ui.SettingsSection
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.feature.stickies.ui.LocalStickyFont
import dev.welles.notes.core.desktop.startDesktopSync
import dev.welles.notes.core.model.CaptureContent
import dev.welles.notes.core.sync.SyncController
import dev.welles.notes.feature.stickies.StickyDesktopPlacement
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin
import org.koin.dsl.bind
import org.koin.dsl.module

/** Stickies' directories, keyring entry, socket and WM_CLASS: unchanged since the first release, so installs keep data and login. */
val StickiesDesktop = DesktopAppSpec(
    name = "Stickies",
    id = "notes",
    clientPlatform = "desktop",
    secretApplication = "dev.welles.notes",
    socketName = System.getenv("NOTES_SOCKET_NAME") ?: "notes.sock",
)

private const val USAGE = """Stickies – Notizzettel auf dem Desktop

  notes                      Hauptfenster öffnen (startet Stickies, falls nötig)
  notes --capture            Schnellerfassung (für ein globales Tastenkürzel)
  notes --new-desktop-sticky neues Sticky direkt auf dem Desktop (für ein globales Tastenkürzel)
  notes --capture-text TEXT  Sticky ohne Fenster anlegen (Skripte)
  notes --background         im Hintergrund starten (Autostart), ohne Hauptfenster
  notes --quit               laufende Instanz beenden
"""

fun main(args: Array<String>) {
    val argList = args.toList()
    val spec = StickiesDesktop
    // WM_CLASS "notes" for the main window; sticky windows use "notes-sticky".
    setWmClass(spec.wmClass)
    if ("--help" in argList || "-h" in argList) return println(USAGE)

    // A second start hands its arguments to the running instance and exits.
    val instance = SingleInstance(spec.socketName)
    if (instance.forward(argList.ifEmpty { listOf("--show") })) return
    if ("--quit" in argList) return
    // Only the running instance shows windows (a forwarding start exits right away).
    preloadSystemFonts()

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    var quit: () -> Unit = { exitProcess(0) }
    val platform = module {
        includes(desktopPlatformModule(spec) { quit() })
        // The stored font is read once here, so the first windows already use it.
        single { StickyFontSetting(get(), scope, runCatching { runBlocking { get<LocalSettingsDao>().get(StickyFontSetting.KEY) } }.getOrNull()) }
        single { StickyFontSection(get()) } bind SettingsSection::class
        single { DesktopStickyWindows(get(), get(), get(), get(), scope) } bind StickyDesktopPlacement::class
    }
    val startupError = runCatching {
        startKoin { modules(notesModules(platform = platform, database = desktopDatabaseModule(spec.dirs.data))) }
        runBlocking { GlobalContext.get().get<NotesDatabase>().contextDao().all() }
    }.exceptionOrNull()

    val koin = GlobalContext.getOrNull()
    val sync = if (startupError == null) koin?.get<SyncController>() else null

    // --capture-text without a running instance: store, try one quick sync, done.
    argList.indexOf("--capture-text").takeIf { it >= 0 }?.let { i ->
        val text = argList.getOrNull(i + 1)?.trim().orEmpty()
        if (startupError != null || text.isEmpty()) exitProcess(1)
        runBlocking {
            koin!!.get<ContextRepository>().ensureDefaultContext()
            koin.get<EntityActions>().capture(CaptureContent(null, text))
            withTimeoutOrNull(15.seconds) { sync?.syncNow() }
        }
        println("Sticky angelegt")
        exitProcess(0)
    }

    val newOnDesktop = "--new-desktop-sticky" in argList
    // A database that cannot be opened shows its error in the main window, whatever was asked for.
    val showMain = MutableStateFlow(startupError != null || ("--background" !in argList && "--capture" !in argList && !newOnDesktop))
    val captureOpen = MutableStateFlow("--capture" in argList)
    val navigation = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val newRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val raise = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    // Not with a database that cannot be opened: the sticky windows (and their font setting) read from it.
    val stickyWindows = if (startupError == null) koin?.getOrNull<DesktopStickyWindows>() else null
    stickyWindows?.openInMainWindow = { id -> showMain.value = true; navigation.tryEmit("stickies/edit?id=$id") }

    instance.listen { forwarded ->
        when {
            "--quit" in forwarded -> quit()
            "--capture" in forwarded -> captureOpen.value = true
            "--new-desktop-sticky" in forwarded -> stickyWindows?.createOnDesktop()
            "--capture-text" in forwarded -> {
                val text = forwarded.getOrNull(forwarded.indexOf("--capture-text") + 1)?.trim().orEmpty()
                if (text.isNotEmpty() && koin != null) scope.launch { koin.get<EntityActions>().capture(CaptureContent(null, text)) }
            }
            "--background" in forwarded -> Unit
            else -> { showMain.value = true; raise.tryEmit(Unit) }
        }
    }

    if (sync != null) {
        // Desktop stickies are always visible, so the live connection stays open while Stickies runs.
        koin!!.startDesktopSync()
        stickyWindows?.start()
        if (newOnDesktop) stickyWindows?.createOnDesktop()
    }

    application(exitProcessOnExit = true) {
        quit = ::exitApplication
        val mainVisible by showMain.collectAsState()
        val capturing by captureOpen.collectAsState()

        // The main window stays in the composition (hidden when closed) so Stickies keeps running in the background.
        DesktopMainWindow(spec, mainVisible, onCloseRequest = { showMain.value = false }, sync, newRequests, navigation, raise) {
            // The font chosen for stickies (settings), for the cards and the editor of the main window.
            val stickyFont = remember { if (startupError == null) runCatching { koin?.get<StickyFontSetting>()?.family }.getOrNull() else null }?.collectAsState()
            CompositionLocalProvider(LocalStickyFont provides stickyFont?.value) {
                NotesApp(startupError = startupError, captureRequests = newRequests, navigationRequests = navigation)
            }
        }

        if (capturing && koin != null) {
            var context by remember { mutableStateOf<dev.welles.notes.core.data.NotesContext?>(null) }
            LaunchedEffect(Unit) {
                val contexts = koin.get<ContextRepository>()
                contexts.ensureDefaultContext()
                val id = contexts.activeIdOrDefault()
                context = contexts.contexts.collectFirst()?.firstOrNull { it.id == id }
            }
            CaptureWindow(
                contextName = context?.name ?: "",
                contextColor = context?.color,
                // The window shows a check mark for a moment and closes itself.
                onSave = { text -> scope.launch { koin.get<EntityActions>().capture(CaptureContent(null, text)) } },
                onClose = { captureOpen.value = false },
            )
        }

        AppTray(
            spec, "Stickies",
            listOf(
                TrayMenuItem("Stickies öffnen") { showMain.value = true },
                TrayMenuItem("Neues Sticky auf dem Desktop") { stickyWindows?.createOnDesktop() },
                TrayMenuItem("Stickies auf diesen Bildschirm holen") { stickyWindows?.rescueAll() },
                TrayMenuItem("Schnell notieren") { captureOpen.value = true },
                TrayMenuItem("Beenden") { exitApplication() },
            ),
            // Desktop stickies run only without a startup error (see above); otherwise a click opens the main window at once.
            onDoubleClick = stickyWindows?.takeIf { sync != null }?.let { w -> { w.createOnDesktop() } },
            onActivate = { showMain.value = true },
        )
    }
}

private suspend fun <T> kotlinx.coroutines.flow.Flow<T>.collectFirst(): T? = firstOrNull()
