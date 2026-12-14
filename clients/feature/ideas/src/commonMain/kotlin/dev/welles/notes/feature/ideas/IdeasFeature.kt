package dev.welles.notes.feature.ideas

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.runtime.Composable
import dev.welles.notes.core.data.CaptureTarget
import dev.welles.notes.core.data.LocalEntityHandler
import dev.welles.notes.core.data.TrashSource
import dev.welles.notes.core.data.str
import dev.welles.notes.core.ui.ClientFeature
import dev.welles.notes.core.ui.FeatureRoutes
import dev.welles.notes.core.ui.Navigator
import dev.welles.notes.core.ui.NotesShell
import dev.welles.notes.core.ui.NotesTheme
import dev.welles.notes.core.ui.StartupErrorScreen
import dev.welles.notes.feature.ideas.data.IDEA_TYPE
import dev.welles.notes.feature.ideas.data.IdeaCaptureTarget
import dev.welles.notes.feature.ideas.data.IdeaHandler
import dev.welles.notes.feature.ideas.data.IdeaHistory
import dev.welles.notes.feature.ideas.data.IdeaRepository
import dev.welles.notes.feature.ideas.data.IdeaText
import dev.welles.notes.feature.ideas.ui.ArchiveScreen
import dev.welles.notes.feature.ideas.ui.IdeaEditorDialog
import dev.welles.notes.feature.ideas.ui.IdeaEditorViewModel
import dev.welles.notes.feature.ideas.ui.IdeasScreen
import dev.welles.notes.feature.ideas.ui.IdeasTopBarActions
import dev.welles.notes.feature.ideas.ui.IdeasViewModel
import dev.welles.notes.feature.ideas.ui.ROUTE_ARCHIVE
import dev.welles.notes.feature.ideas.ui.ROUTE_IDEAS
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.receiveAsFlow
import org.koin.core.module.dsl.viewModelOf
import org.koin.core.qualifier.named
import org.koin.dsl.bind
import org.koin.dsl.module

object IdeasFeature : ClientFeature {
    override val key = "ideas"
    override val title = "Ideen"
    override val icon = Icons.Outlined.Lightbulb
    override val route = ROUTE_IDEAS

    /** "Neu" (and the widget) opens the editor for a new idea over the list. */
    override val creator: @Composable (initialText: String, onClose: () -> Unit) -> Unit = { text, onClose -> IdeaEditorDialog(null, onClose, initialText = text) }

    /** The list's own "Neue Idee" field replaces the shell's "Neu" and capture row. */
    override val ownQuickAdd = true

    override fun routes(builder: FeatureRoutes) {
        builder.screen(ROUTE_IDEAS) { _, _ -> IdeasScreen() }
        builder.screen(ROUTE_ARCHIVE) { _, _ -> ArchiveScreen() }
    }

    @Composable
    override fun TopBarActions(navigator: Navigator) = IdeasTopBarActions(navigator)
}

/** Ideas to open in the editor over the list, asked for from outside (an assistant); one waits until the list is shown. */
class IdeaOpenRequests {
    private val channel = Channel<String>(Channel.CONFLATED)
    val requests: Flow<String> = channel.receiveAsFlow()

    fun open(id: String) {
        channel.trySend(id)
    }
}

/**
 * Everything the ideas module registers. Needs an [dev.welles.notes.feature.ideas.data.IdeaDao] from the app's
 * database and the core with [dev.welles.notes.feature.ideas.data.IdeasContextKind] (`coreModule(IdeasContextKind)`).
 */
val ideasModule = module {
    single { IdeaHandler(get()) } bind LocalEntityHandler::class
    single { IdeaRepository(get(), get()) }
    single { IdeaHistory(get()) }
    single(named("trash:$IDEA_TYPE")) { TrashSource(IDEA_TYPE, "Idee", { it.str("title")?.takeIf { t -> t.isNotBlank() } ?: IdeaText.firstLine(it.str("content") ?: "") }) }
    single { IdeaCaptureTarget(get()) } bind CaptureTarget::class
    single { IdeaOpenRequests() }
    single { IdeaAssistant(get(), get()) }
    single<ClientFeature> { IdeasFeature }
    viewModelOf(::IdeasViewModel)
    viewModelOf(::IdeaEditorViewModel)
}

/** The Ideen app: the shell with its contexts, the list, the archive and the settings. */
@Composable
fun IdeasApp(
    startupError: Throwable? = null,
    captureRequests: Flow<Unit> = emptyFlow(),
    navigationRequests: Flow<String> = emptyFlow(),
) {
    NotesTheme {
        if (startupError != null) StartupErrorScreen(startupError, "Ideen")
        else NotesShell(captureRequests, navigationRequests)
    }
}
