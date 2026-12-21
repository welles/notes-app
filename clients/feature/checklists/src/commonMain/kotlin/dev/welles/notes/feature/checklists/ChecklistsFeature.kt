package dev.welles.notes.feature.checklists

import androidx.compose.runtime.Composable
import dev.welles.notes.core.data.LocalEntityHandler
import dev.welles.notes.core.data.TrashSource
import dev.welles.notes.core.data.str
import dev.welles.notes.core.ui.ClientFeature
import dev.welles.notes.core.ui.FeatureRoutes
import dev.welles.notes.core.ui.NotesShell
import dev.welles.notes.core.ui.NotesTheme
import dev.welles.notes.core.ui.StartupErrorScreen
import dev.welles.notes.feature.checklists.data.ChecklistRepository
import dev.welles.notes.feature.checklists.data.ChecklistCaptureTarget
import dev.welles.notes.feature.checklists.data.IconHandler
import dev.welles.notes.feature.checklists.data.ItemHandler
import dev.welles.notes.feature.checklists.data.RUN_TYPE
import dev.welles.notes.feature.checklists.data.RunHandler
import dev.welles.notes.feature.checklists.data.SectionHandler
import dev.welles.notes.feature.checklists.data.TEMPLATE_TYPE
import dev.welles.notes.feature.checklists.data.TemplateHandler
import dev.welles.notes.feature.checklists.ui.ChecklistViewModel
import dev.welles.notes.feature.checklists.ui.ChecklistsScreen
import dev.welles.notes.feature.checklists.ui.ChecklistsViewModel
import dev.welles.notes.feature.checklists.ui.ROUTE_CHECKLISTS
import dev.welles.notes.feature.checklists.ui.ROUTE_RUN
import dev.welles.notes.feature.checklists.ui.ROUTE_TEMPLATE
import dev.welles.notes.feature.checklists.ui.RunScreen
import dev.welles.notes.feature.checklists.ui.TemplateScreen
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.koin.core.module.dsl.viewModelOf
import org.koin.core.qualifier.named
import org.koin.dsl.bind
import org.koin.dsl.module

object ChecklistsFeature : ClientFeature {
    override val key = "checklists"
    override val title = "Checklisten"
    override val icon = ChecklistsAppIcon
    override val route = ROUTE_CHECKLISTS

    /** The start page has its own "Neue Vorlage" and "Leerer Lauf". */
    override val ownQuickAdd = true

    override fun routes(builder: FeatureRoutes) {
        builder.screen(ROUTE_CHECKLISTS) { _, nav -> ChecklistsScreen(nav) }
        builder.screen(ROUTE_TEMPLATE) { args, nav -> args["id"]?.let { TemplateScreen(it, nav) } }
        builder.screen(ROUTE_RUN) { args, nav -> args["id"]?.let { RunScreen(it, nav) } }
    }
}

/**
 * Everything the checklists module registers. Needs the DAOs of [dev.welles.notes.feature.checklists.data.ChecklistsDatabase]
 * and the core with [dev.welles.notes.feature.checklists.data.ChecklistsContextKind].
 */
val checklistsModule = module {
    single { TemplateHandler(get()) } bind LocalEntityHandler::class
    single { RunHandler(get()) } bind LocalEntityHandler::class
    single { SectionHandler(get()) } bind LocalEntityHandler::class
    single { ItemHandler(get()) } bind LocalEntityHandler::class
    single { IconHandler(get()) } bind LocalEntityHandler::class
    single { ChecklistRepository(get(), get(), get(), get(), get(), get()) }
    single { ChecklistCaptureTarget() } bind dev.welles.notes.core.data.CaptureTarget::class
    single(named("trash:$TEMPLATE_TYPE")) { TrashSource(TEMPLATE_TYPE, "Vorlage", { it.str("title") ?: "" }) }
    single(named("trash:$RUN_TYPE")) { TrashSource(RUN_TYPE, "Lauf", { it.str("title") ?: "" }) }
    single<ClientFeature> { ChecklistsFeature }
    viewModelOf(::ChecklistsViewModel)
    viewModelOf(::ChecklistViewModel)
}

/** The Checklisten app: the shell with its contexts, runs and templates, the trash and the settings. */
@Composable
fun ChecklistsApp(startupError: Throwable? = null, navigationRequests: Flow<String> = emptyFlow()) {
    NotesTheme {
        if (startupError != null) StartupErrorScreen(startupError, "Checklisten")
        else NotesShell(navigationRequests = navigationRequests)
    }
}
