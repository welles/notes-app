package dev.welles.notes.core.desktop

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.welles.notes.core.ui.FormColumn
import dev.welles.notes.core.ui.Navigator
import dev.welles.notes.core.ui.SETTINGS_APP
import dev.welles.notes.core.ui.SettingsSection
import dev.welles.notes.core.ui.SettingsStatus

/** Desktop "App" page: the version (the desktop app is updated with the system's package manager). */
class DesktopAppSection(private val appName: String, private val version: String) : SettingsSection {
    override val order = 90
    override val key = SETTINGS_APP
    override val title = "App"
    override val icon = Icons.Outlined.Info

    @Composable
    override fun status() = SettingsStatus("Version $version")

    @Composable
    override fun Content(navigator: Navigator) {
        FormColumn { Text("$appName $version", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(16.dp)) }
    }
}

/** "Beenden" as the last settings row: closing the window may only hide the app, this ends it. */
class QuitSection(private val quit: () -> Unit) : SettingsSection {
    override val order = 99
    override val key = "quit"
    override val title = "Beenden"
    override val icon = Icons.Outlined.PowerSettingsNew
    override val action: () -> Unit get() = quit

    @Composable
    override fun Content(navigator: Navigator) {}
}
