package dev.welles.notes.core.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import java.awt.SystemTray
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Whether there is a system tray (X11 XEmbed, e.g. Cinnamon). Waited for, not checked once: started with the session
 * (autostart), the app may come up before the panel. Once true it stays true: if the panel restarts, AWT re-docks the
 * icon itself, and removing the Compose `Tray` while no tray is there would throw.
 */
@Composable
fun rememberTrayAvailable(): State<Boolean> = produceState(false) {
    while (!value) {
        value = withContext(Dispatchers.IO) { runCatching { SystemTray.isSupported() }.getOrDefault(false) }
        if (!value) delay(2.seconds)
    }
}
