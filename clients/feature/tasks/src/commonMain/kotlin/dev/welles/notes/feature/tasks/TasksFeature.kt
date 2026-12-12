package dev.welles.notes.feature.tasks

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.runtime.Composable
import dev.welles.notes.core.data.CaptureTarget
import dev.welles.notes.core.data.LocalEntityHandler
import dev.welles.notes.core.ui.ClientFeature
import dev.welles.notes.core.ui.FeatureRoutes
import dev.welles.notes.core.ui.Navigator
import dev.welles.notes.core.ui.NotesShell
import dev.welles.notes.core.ui.NotesTheme
import dev.welles.notes.core.ui.StartupErrorScreen
import dev.welles.notes.feature.tasks.data.TaskCaptureTarget
import dev.welles.notes.feature.tasks.data.TaskCheckOffs
import dev.welles.notes.feature.tasks.data.TaskHandler
import dev.welles.notes.feature.tasks.data.TaskRepository
import dev.welles.notes.feature.tasks.data.PlaceHandler
import dev.welles.notes.feature.tasks.data.PlaceRepository
import dev.welles.notes.feature.tasks.ui.DoneScreen
import dev.welles.notes.feature.tasks.ui.DoneViewModel
import dev.welles.notes.feature.tasks.ui.ROUTE_DONE
import dev.welles.notes.feature.tasks.ui.ROUTE_PLACES
import dev.welles.notes.feature.tasks.ui.PlacesScreen
import dev.welles.notes.feature.tasks.ui.PlacesViewModel
import dev.welles.notes.feature.tasks.ui.ROUTE_TASKS
import dev.welles.notes.feature.tasks.ui.TaskEditorDialog
import dev.welles.notes.feature.tasks.ui.TaskEditorViewModel
import dev.welles.notes.feature.tasks.ui.TasksScreen
import dev.welles.notes.feature.tasks.ui.TasksTopBarActions
import dev.welles.notes.feature.tasks.ui.TasksViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import dev.welles.notes.core.data.TrashSource
import dev.welles.notes.core.data.str
import dev.welles.notes.feature.tasks.data.TASK_TYPE
import dev.welles.notes.feature.tasks.data.PLACE_TYPE
import org.koin.core.qualifier.named
import org.koin.core.module.dsl.viewModelOf
import org.koin.dsl.bind
import org.koin.dsl.module

object TasksFeature : ClientFeature {
    override val key = "tasks"
    override val title = "Aufgaben"
    override val icon = Icons.Outlined.TaskAlt
    override val route = ROUTE_TASKS

    /** "Neu" opens the editor for a new task over the list. */
    override val creator: @Composable (initialText: String, onClose: () -> Unit) -> Unit = { text, onClose -> TaskEditorDialog(null, onClose, initialTitle = text) }

    /** The list's own "Neue Aufgabe" field replaces the shell's "Neu" and capture row. */
    override val ownQuickAdd = true

    override fun routes(builder: FeatureRoutes) {
        builder.screen(ROUTE_TASKS) { _, _ -> TasksScreen() }
        builder.screen(ROUTE_DONE) { _, _ -> DoneScreen() }
        builder.screen(ROUTE_PLACES) { _, _ -> PlacesScreen() }
    }

    @Composable
    override fun TopBarActions(navigator: Navigator) = TasksTopBarActions(navigator)
}

/**
 * Everything the tasks module registers. Needs a [dev.welles.notes.feature.tasks.data.TaskDao] from the app's
 * database and the core with [dev.welles.notes.feature.tasks.data.TasksContextKind] (`coreModule(TasksContextKind)`).
 */
val tasksModule = module {
    single { TaskHandler(get()) } bind LocalEntityHandler::class
    single { TaskRepository(get(), get(), places = get()) }
    single { PlaceHandler(get()) } bind LocalEntityHandler::class
    single(named("trash:$TASK_TYPE")) { TrashSource(TASK_TYPE, "Aufgabe", { it.str("title") ?: "" }) }
    single(named("trash:$PLACE_TYPE")) { TrashSource(PLACE_TYPE, "Ort", { it.str("name") ?: "" }, detail = { it.str("address") }) }
    single { PlaceRepository(get(), get()) }
    single { TaskCaptureTarget(get()) } bind CaptureTarget::class
    single { TaskCheckOffs(get(), get()) }
    single { TaskViewSettings(get()) }
    single { TaskDates() }
    single { TaskOpenRequests() }
    single { TaskAssistant(get(), get()) }
    single<ClientFeature> { TasksFeature }
    viewModelOf(::TasksViewModel)
    viewModelOf(::TaskEditorViewModel)
    viewModelOf(::DoneViewModel)
    viewModelOf(::PlacesViewModel)
}

/** The Aufgaben app: the shell with its contexts, the list, the completed tasks and the settings. */
@Composable
fun TasksApp(
    startupError: Throwable? = null,
    captureRequests: Flow<Unit> = emptyFlow(),
    navigationRequests: Flow<String> = emptyFlow(),
) {
    NotesTheme {
        if (startupError != null) StartupErrorScreen(startupError, "Aufgaben")
        else NotesShell(captureRequests, navigationRequests)
    }
}
