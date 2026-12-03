package dev.welles.notes.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.welles.notes.core.sync.AppUpdater
import dev.welles.notes.core.sync.UpdateState

/** Settings › App: installed version and the one primary button for the update's current step. */
class AppUpdateSection(private val updater: AppUpdater) : SettingsSection {
    override val order = 90
    override val key = SETTINGS_APP
    override val title = "App"
    override val icon = Icons.Outlined.Info

    @Composable
    override fun status(): SettingsStatus {
        val state by updater.state.collectAsStateCompat()
        return when (val s = state) {
            is UpdateState.Failed -> SettingsStatus("Update fehlgeschlagen", alert = true)
            else -> s.release()?.let { SettingsStatus("Version ${it.versionName} verfügbar") }
                ?: SettingsStatus("Version ${updater.currentVersion}")
        }
    }

    @Composable
    override fun Content(navigator: Navigator) {
        val state by updater.state.collectAsStateCompat()
        // Download finished while this page is on screen: install right away (the user is waiting here).
        // Otherwise [UpdateState.Ready] waits for "Installieren", so the app is not ended in the middle of an edit.
        var sawDownload by remember { mutableStateOf(false) }
        LaunchedEffect(state) {
            if (state is UpdateState.Downloading) sawDownload = true
            else if (state is UpdateState.Ready && sawDownload) { sawDownload = false; updater.install() }
            else sawDownload = false
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column {
                Text("Version ${updater.currentVersion}", style = MaterialTheme.typography.titleMedium)
                val line = when (val s = state) {
                    UpdateState.Idle -> null
                    UpdateState.Checking -> "Suche …"
                    UpdateState.UpToDate -> "Aktuell"
                    is UpdateState.Available -> "Version ${s.release.versionName} verfügbar"
                    is UpdateState.NeedsPermission -> "Installation aus dieser Quelle erlauben"
                    is UpdateState.Downloading -> "Lade Version ${s.release.versionName} …"
                    is UpdateState.Ready -> "Version ${s.release.versionName} bereit"
                    is UpdateState.Installing -> "Installiere Version ${s.release.versionName} …"
                    is UpdateState.Failed -> s.message.ifBlank { "Update fehlgeschlagen" }
                }
                if (line != null) Text(
                    line, style = MaterialTheme.typography.bodySmall,
                    color = if (state is UpdateState.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            (state as? UpdateState.Downloading)?.let { s ->
                val progress = s.progress
                if (progress != null) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                when (val s = state) {
                    is UpdateState.Available -> Button(onClick = updater::install) { Text("Aktualisieren") }
                    is UpdateState.NeedsPermission -> Button(onClick = updater::install) { Text("Erlauben") }
                    is UpdateState.Ready -> Button(onClick = updater::install) { Text("Installieren") }
                    is UpdateState.Installing -> Button(onClick = updater::install) { Text("Fortsetzen") }
                    is UpdateState.Failed -> if (s.release != null) Button(onClick = updater::install) { Text("Erneut versuchen") }
                    else -> {}
                }
                val busy = state is UpdateState.Checking || state is UpdateState.Downloading || state is UpdateState.Installing
                OutlinedButton(onClick = updater::check, enabled = !busy) { Text("Nach Updates suchen") }
            }
        }
    }
}
