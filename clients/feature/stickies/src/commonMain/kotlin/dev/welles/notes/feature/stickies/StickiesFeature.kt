package dev.welles.notes.feature.stickies

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.StickyNote2
import dev.welles.notes.core.data.CaptureTarget
import dev.welles.notes.core.data.LocalEntityHandler
import dev.welles.notes.core.ui.ClientFeature
import dev.welles.notes.core.ui.FeatureRoutes
import dev.welles.notes.feature.stickies.data.StickyCaptureTarget
import dev.welles.notes.feature.stickies.data.StickyHandler
import dev.welles.notes.feature.stickies.data.StickyRepository
import dev.welles.notes.feature.stickies.ui.ROUTE_EDIT
import dev.welles.notes.feature.stickies.ui.StickiesScreen
import dev.welles.notes.feature.stickies.ui.StickiesViewModel
import dev.welles.notes.feature.stickies.ui.EditRequest
import dev.welles.notes.feature.stickies.ui.StickyEditorDialog
import androidx.compose.runtime.Composable
import dev.welles.notes.feature.stickies.ui.StickyEditorViewModel
import dev.welles.notes.core.data.Trash
import dev.welles.notes.core.data.TrashSource
import dev.welles.notes.core.data.str
import dev.welles.notes.feature.stickies.data.STICKY_TYPE
import org.koin.core.qualifier.named
import org.koin.core.module.dsl.viewModelOf
import org.koin.dsl.bind
import org.koin.dsl.module

object StickiesFeature : ClientFeature {
    override val key = "stickies"
    override val title = "Stickies"
    override val icon = Icons.Outlined.StickyNote2
    override val route = "stickies"
    /** "Neu" floats a fresh sticky over the board; the board stays as it is. */
    override val creator: @Composable (initialText: String, onClose: () -> Unit) -> Unit = { text, onClose -> StickyEditorDialog(null, onClose, initialText = text) }

    override fun routes(builder: FeatureRoutes) {
        builder.screen(route) { _, nav -> StickiesScreen(nav) }
        builder.screen(ROUTE_EDIT) { args, nav -> StickiesScreen(nav, routeEdit = EditRequest(args["id"])) }
    }
}

/**
 * Everything the Stickies module registers – the single place it plugs into the app.
 * Needs a [dev.welles.notes.feature.stickies.data.StickyDao] from the app's database.
 */
val stickiesModule = module {
    single { StickyHandler(get()) } bind LocalEntityHandler::class
    single(named("trash:$STICKY_TYPE")) { StickyTrash }
    single { StickyRepository(get(), get()) }
    single { StickyCaptureTarget(get()) } bind CaptureTarget::class
    single<ClientFeature> { StickiesFeature }
    viewModelOf(::StickiesViewModel)
    viewModelOf(::StickyEditorViewModel)
}

/** Stickies in the trash; an empty one (e.g. taken off the desktop unwritten) is not worth keeping. As on the server. */
val StickyTrash = TrashSource(
    STICKY_TYPE, "Sticky",
    title = { d -> d.str("title")?.takeIf { it.isNotBlank() } ?: Trash.firstLine(d.str("content")) },
    include = { d -> !d.str("title").isNullOrBlank() || !d.str("content").isNullOrBlank() },
)
