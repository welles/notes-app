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
 * The app's tray icon with [items] as its menu; a click runs [onActivate]. Returns whether the app stays reachable
 * without its window: there is an icon, or one is about to come.
 *
 * As a StatusNotifierItem where the desktop shows those (KDE Plasma, Cinnamon), else – after a grace period for a
 * panel that starts after the app – as AWT's XEmbed icon. The StatusNotifierItem takes over again as soon as it is
 * shown; when it is lost, the grace period starts over.
 */
@Composable
fun ApplicationScope.AppTray(spec: DesktopAppSpec, tooltip: String, items: List<TrayMenuItem>, onActivate: () -> Unit): Boolean {
    // D-Bus calls come in on their own threads: hand them to the UI thread like AWT's own tray does.
    val onUi: (() -> Unit) -> () -> Unit = { action -> { EventQueue.invokeLater(action) } }
    val image = remember { StatusNotifier.iconImage(spec) }
    val notifier = remember {
        image?.let { StatusNotifier(spec.id, tooltip, it, items.map { item -> TrayMenuItem(item.label, onUi(item.onClick)) }, onUi(onActivate)) }
    }
    var shown by remember { mutableStateOf(false) }
    var busUp by remember { mutableStateOf(notifier != null) }
    var waitOver by remember { mutableStateOf(false) }
    LaunchedEffect(notifier) {
        if (notifier != null) busUp = withContext(Dispatchers.IO) { notifier.start { shown = it } }
    }
    LaunchedEffect(shown) {
        waitOver = false
        if (!shown) {
            delay(10.seconds)
            waitOver = true
        }
    }
    DisposableEffect(notifier) { onDispose { notifier?.close() } }

    val awtAvailable by rememberTrayAvailable()
    val icon = appIcon(spec)
    val awt = !shown && (waitOver || !busUp) && awtAvailable && icon != null
    if (awt) {
        Tray(icon = icon!!, tooltip = tooltip, onAction = onActivate) {
            items.forEach { Item(it.label, onClick = it.onClick) }
        }
    }
    return shown || awt || (busUp && !waitOver && awtAvailable && icon != null)
}
