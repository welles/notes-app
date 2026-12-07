package dev.welles.notes.core.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.Tray
import java.awt.EventQueue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * The app's tray icon with [items] as its menu; a click runs [onActivate]. Returns whether there is one, i.e. whether
 * the app stays reachable without its window.
 *
 * As a StatusNotifierItem where the desktop has a watcher (KDE Plasma, Cinnamon), else – after a grace period for a
 * panel that starts after the app – as AWT's XEmbed icon. Once the StatusNotifierItem is registered it stays the only
 * one (it re-registers with a restarted panel by itself).
 */
@Composable
fun ApplicationScope.AppTray(spec: DesktopAppSpec, tooltip: String, items: List<TrayMenuItem>, onActivate: () -> Unit): Boolean {
    // D-Bus calls come in on their own threads: hand them to the UI thread like AWT's own tray does.
    val onUi: (() -> Unit) -> () -> Unit = { action -> { EventQueue.invokeLater(action) } }
    var notifierActive by remember { mutableStateOf(false) }
    var graceOver by remember { mutableStateOf(false) }
    val notifier = remember {
        StatusNotifier(spec.id, tooltip, StatusNotifier.iconImage(spec), items.map { TrayMenuItem(it.label, onUi(it.onClick)) }, onUi(onActivate))
    }
    LaunchedEffect(notifier) {
        withContext(Dispatchers.IO) { notifier.start { notifierActive = true } }
        delay(10.seconds)
        graceOver = true
    }
    DisposableEffect(notifier) { onDispose { notifier.close() } }

    val awtAvailable by rememberTrayAvailable()
    val awt = !notifierActive && graceOver && awtAvailable && appIcon(spec) != null
    if (awt) {
        Tray(icon = appIcon(spec)!!, tooltip = tooltip, onAction = onActivate) {
            items.forEach { Item(it.label, onClick = it.onClick) }
        }
    }
    return notifierActive || awt
}
