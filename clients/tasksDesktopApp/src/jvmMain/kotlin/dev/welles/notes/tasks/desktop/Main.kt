package dev.welles.notes.tasks.desktop

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.application
import androidx.room.Room
import dev.welles.notes.core.data.checkDatabaseVersion
import dev.welles.notes.core.desktop.DesktopAppSpec
import dev.welles.notes.core.desktop.DesktopDirs
import dev.welles.notes.core.desktop.DesktopMainWindow
import dev.welles.notes.core.desktop.SingleInstance
import dev.welles.notes.core.desktop.appIcon
import dev.welles.notes.core.desktop.rememberTrayAvailable
import dev.welles.notes.core.desktop.desktopPlatformModule
import dev.welles.notes.core.desktop.setWmClass
import dev.welles.notes.core.desktop.startDesktopSync
import dev.welles.notes.core.ui.coreModule
import dev.welles.notes.core.ui.syncModule
import dev.welles.notes.feature.tasks.TasksApp
import dev.welles.notes.feature.tasks.data.TasksContextKind
import dev.welles.notes.feature.tasks.data.TasksDatabase
import dev.welles.notes.feature.tasks.data.tasksDatabaseModule
import dev.welles.notes.feature.tasks.tasksModule
import java.io.File
import kotlin.system.exitProcess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin
import org.koin.core.module.Module

/** Own directories, keyring entry, socket, WM_CLASS and server platform: nothing is shared with Stickies. */
val TasksDesktop = DesktopAppSpec(
    name = "Aufgaben",
    id = "notes-tasks",
    clientPlatform = "desktop-tasks",
    secretApplication = "dev.welles.notes.tasks",
)

private const val USAGE = """Aufgaben – Aufgabenliste auf dem Desktop

  notes-tasks                Hauptfenster öffnen (startet Aufgaben, falls nötig)
  notes-tasks --background   im Hintergrund starten (Autostart), ohne Hauptfenster
  notes-tasks --quit         laufende Instanz beenden
"""

/** All modules of the desktop app: own contexts (tasks.context), sync of the tasks types only, the tasks module. */
fun tasksDesktopModules(spec: DesktopAppSpec, dirs: DesktopDirs, quit: () -> Unit): List<Module> = listOf(
    desktopPlatformModule(spec, dirs, quit = quit),
    tasksDatabaseModule(
        builder = {
            val file = File(dirs.data, TasksDatabase.FILE_NAME)
            checkDatabaseVersion(file.absolutePath, TasksDatabase.VERSION)
            Room.databaseBuilder<TasksDatabase>(file.absolutePath)
        },
        io = Dispatchers.IO,
    ),
    coreModule(TasksContextKind),
    syncModule(pullOwnTypesOnly = true),
    tasksModule,
)

fun main(args: Array<String>) {
    val argList = args.toList()
    val spec = TasksDesktop
    setWmClass(spec.wmClass)
    if ("--help" in argList || "-h" in argList) return println(USAGE)

    // A second start hands its arguments to the running instance and exits.
    val instance = SingleInstance(spec.socketName)
    if (instance.forward(argList.ifEmpty { listOf("--show") })) return
    if ("--quit" in argList) return

    var quit: () -> Unit = { exitProcess(0) }
    val startupError = runCatching {
        startKoin { modules(tasksDesktopModules(spec, spec.dirs) { quit() }) }
        runBlocking { GlobalContext.get().get<TasksDatabase>().contextDao().all() }
    }.exceptionOrNull()
    val sync = if (startupError == null) GlobalContext.get().startDesktopSync() else null

    // A database that cannot be opened shows its error in the main window, also when started in the background.
    val showMain = MutableStateFlow(startupError != null || "--background" !in argList)
    val navigation = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val newRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val raise = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    instance.listen { forwarded ->
        when {
            "--quit" in forwarded -> quit()
            "--background" in forwarded -> Unit
            else -> { showMain.value = true; raise.tryEmit(Unit) }
        }
    }

    application(exitProcessOnExit = true) {
        quit = ::exitApplication
        val mainVisible by showMain.collectAsState()
        // Tray icon whenever a tray is there (X11 XEmbed, e.g. Cinnamon). Without one, closing the window quits.
        val tray = rememberTrayAvailable().value && appIcon(spec) != null

        DesktopMainWindow(
            spec, mainVisible,
            onCloseRequest = { if (tray) showMain.value = false else exitApplication() },
            sync, newRequests, navigation, raise,
        ) {
            TasksApp(startupError = startupError, captureRequests = newRequests, navigationRequests = navigation)
        }

        if (tray) {
            Tray(icon = appIcon(spec) ?: return@application, tooltip = spec.name, onAction = { showMain.value = true }) {
                Item("Aufgaben öffnen") { showMain.value = true }
                Item("Neue Aufgabe") { showMain.value = true; newRequests.tryEmit(Unit) }
                Item("Beenden") { exitApplication() }
            }
        }
    }
}
