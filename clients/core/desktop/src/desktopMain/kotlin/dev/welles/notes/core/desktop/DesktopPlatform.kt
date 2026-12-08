package dev.welles.notes.core.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.rememberWindowState
import dev.welles.notes.core.sync.ClientInfo
import dev.welles.notes.core.sync.CredentialStore
import dev.welles.notes.core.sync.ImageStore
import dev.welles.notes.core.sync.LiveSync
import dev.welles.notes.core.sync.SyncController
import dev.welles.notes.core.ui.ROUTE_SETTINGS
import dev.welles.notes.core.ui.SettingsSection
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.imageio.ImageIO
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import org.koin.core.Koin
import org.koin.dsl.bind
import org.koin.dsl.module

/** The desktop platform of one app: its keyring entry, its `Notes-Client` platform, the "App" and "Beenden" settings rows. */
fun desktopPlatformModule(spec: DesktopAppSpec, dirs: DesktopDirs = spec.dirs, version: String = DESKTOP_VERSION, quit: () -> Unit) = module {
    single<CredentialStore> { DesktopCredentialStore(dirs.config, spec.secretAttributes, spec::secretLabel) }
    single { ClientInfo(spec.clientPlatform, version) }
    single { ImageStore(java.io.File(dirs.data, "images").path) }
    single { DesktopAppSection(spec.name, version) } bind SettingsSection::class
    single { QuitSection(quit) } bind SettingsSection::class
}

/** Sync now, every 5 minutes, and live while the app runs (desktop apps stay in the background). */
fun Koin.startDesktopSync(): SyncController = get<SyncController>().also { sync ->
    sync.requestSync()
    sync.startPeriodic(5.minutes)
    get<LiveSync>().start()
}

/**
 * The main window: stays in the composition and is only hidden ([visible]) so the app keeps running in the background.
 * Comes to the front when shown and on every [raiseRequests] (a second start while it is open, perhaps minimised or
 * behind other windows), syncs when focused; Ctrl+N asks for a new entry, Ctrl+, opens the settings.
 */
@Composable
fun DesktopMainWindow(
    spec: DesktopAppSpec,
    visible: Boolean,
    onCloseRequest: () -> Unit,
    sync: SyncController?,
    newRequests: MutableSharedFlow<Unit>,
    navigation: MutableSharedFlow<String>,
    raiseRequests: Flow<Unit> = emptyFlow(),
    content: @Composable FrameWindowScope.() -> Unit,
) {
    val state = rememberWindowState(width = 1000.dp, height = 720.dp)
    Window(
        onCloseRequest = onCloseRequest,
        visible = visible,
        title = spec.name,
        state = state,
        icon = appIcon(spec),
        // Esc is not handled here: Compose turns it into "back" after this, so dialogs and menus close first.
        onKeyEvent = { e ->
            if (e.type != KeyEventType.KeyDown || !e.isCtrlPressed || e.isAltPressed || e.isShiftPressed) false
            else when (e.key) {
                Key.N -> newRequests.tryEmit(Unit)
                Key.Comma -> navigation.tryEmit(ROUTE_SETTINGS)
                else -> false
            }
        },
    ) {
        LaunchedEffect(visible) { if (visible) { window.toFront(); window.requestFocus() } }
        LaunchedEffect(Unit) {
            raiseRequests.collect { if (window.isVisible) { state.isMinimized = false; window.toFront(); window.requestFocus() } }
        }
        DisposableEffect(window) {
            val listener = object : WindowAdapter() {
                override fun windowGainedFocus(e: WindowEvent?) { sync?.requestSync() }
            }
            window.addWindowFocusListener(listener)
            onDispose { window.removeWindowFocusListener(listener) }
        }
        content()
    }
}

private val icons = mutableMapOf<String, BitmapPainter?>()

/** The app's icon ([DesktopAppSpec.iconResource]) for window and tray; null if missing. */
fun appIcon(spec: DesktopAppSpec): BitmapPainter? = icons.getOrPut(spec.iconResource) {
    runCatching {
        DesktopAppSpec::class.java.getResourceAsStream(spec.iconResource)?.use { BitmapPainter(ImageIO.read(it).toComposeImageBitmap()) }
    }.getOrNull()
}
