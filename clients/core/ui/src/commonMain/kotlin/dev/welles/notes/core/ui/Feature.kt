package dev.welles.notes.core.ui

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * A client module's single registration point in the shell (navigation entry + screen). Registered via Koin.
 * The shell shows a navigation bar only once there is more than one feature.
 */
interface ClientFeature {
    val key: String
    val title: String
    val icon: ImageVector

    /** Start route of the module; it may register further routes in [routes]. */
    val route: String

    /**
     * The module's own editor for a new entry, shown over the current screen (no route change, the board keeps its
     * scroll position). If set, "Neu" (and quick capture from outside, when the module is the default capture target)
     * opens it instead of the generic capture dialog.
     */
    val creator: (@Composable (initialText: String, onClose: () -> Unit) -> Unit)? get() = null

    /** The start screen has its own field for new entries: the shell then shows neither "Neu" nor its capture row there. */
    val ownQuickAdd: Boolean get() = false

    fun routes(builder: FeatureRoutes)

    /** Extra top bar actions while the module's start screen is shown (e.g. sorting), left of the settings. */
    @Composable
    fun TopBarActions(navigator: Navigator) {}
}

/** Lets a feature add its screens to the shell's navigation graph without knowing navigation-compose. */
interface FeatureRoutes {
    fun screen(route: String, content: @Composable (args: Map<String, String>, navigator: Navigator) -> Unit)
}

interface Navigator {
    fun navigate(route: String)
    fun back()
}

/**
 * A row on the settings screen (icon, title, status line) leading to its own page. Core and modules contribute
 * sections via Koin (e.g. Verbindung, App).
 */
interface SettingsSection {
    val order: Int
    val key: String
    val title: String
    val icon: ImageVector

    /** Status line under the title, e.g. "Verbunden · notes.example.org". */
    @Composable
    fun status(): SettingsStatus? = null

    /** Rows that do something instead of opening a page (e.g. "Beenden" on the desktop). */
    val action: (() -> Unit)? get() = null

    @Composable
    fun Content(navigator: Navigator)
}

data class SettingsStatus(val text: String, val alert: Boolean = false)

/** Coroutine scope of the shell: for snackbars that must outlive the screen or dialog that shows them. */
val LocalAppScope = androidx.compose.runtime.compositionLocalOf<kotlinx.coroutines.CoroutineScope?> { null }

/** Snackbar host of the shell (e.g. "Sticky gelöscht – Rückgängig"). */
val LocalSnackbar = staticCompositionLocalOf<SnackbarHostState> { error("No snackbar host") }

/** Intent extras understood by the app's main entry (used by Android widgets and shortcuts). */
object AppIntents {
    const val EXTRA_CAPTURE = "dev.welles.notes.CAPTURE"
    const val EXTRA_OPEN_STICKY = "dev.welles.notes.OPEN_STICKY"

    /** Switch to this context first (context widget: header and "+"). */
    const val EXTRA_CONTEXT = "dev.welles.notes.CONTEXT"
}
