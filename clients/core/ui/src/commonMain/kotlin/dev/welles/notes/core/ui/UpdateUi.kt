package dev.welles.notes.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.welles.notes.core.sync.AppRelease
import dev.welles.notes.core.sync.AppUpdater
import dev.welles.notes.core.sync.UpdateState
import kotlinx.coroutines.flow.MutableStateFlow

/** Settings › App: installed version, the update as a card while there is one, and "Nach Updates suchen". */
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
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column {
                Text("Version ${updater.currentVersion}", style = MaterialTheme.typography.titleMedium)
                val s = state
                // A failed check (no release yet) has no card: its message goes here.
                val failedCheck = s is UpdateState.Failed && s.release == null
                val line = when {
                    s == UpdateState.Checking -> "Suche …"
                    s == UpdateState.UpToDate -> "Aktuell"
                    failedCheck -> (s as UpdateState.Failed).message.ifBlank { "Suche fehlgeschlagen" }
                    else -> null
                }
                if (line != null) Text(
                    line, style = MaterialTheme.typography.bodySmall,
                    color = if (failedCheck) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // The user is waiting on this page: a finished download installs right away.
            UpdateBanner(updater, dismissible = false, installWhenReady = true)
            val busy = state is UpdateState.Checking || state is UpdateState.Downloading || state is UpdateState.Installing
            OutlinedButton(onClick = updater::check, enabled = !busy) { Text("Nach Updates suchen") }
        }
    }
}

/** Version whose offer was put off with "Später": hidden until the app starts again or a newer one comes. */
private val dismissedVersion = MutableStateFlow(0)

/**
 * The update as an eye-catching card (as in the weight tracker): icon, version and size, the button for the current
 * step, its progress, or what went wrong. Nothing while there is no update (also not for a failed manual check without
 * a release: that is shown in the settings). With [dismissible] it can be put off ("Später", not while loading or
 * installing) until the app starts again or a newer version comes.
 * With [installWhenReady] a download started while the card is on screen installs right away; otherwise
 * [UpdateState.Ready] waits for "Jetzt installieren", so the app is not ended in the middle of an edit.
 */
@Composable
fun UpdateBanner(updater: AppUpdater, modifier: Modifier = Modifier, dismissible: Boolean = true, installWhenReady: Boolean = false) {
    val state by updater.state.collectAsStateCompat()
    val dismissed by dismissedVersion.collectAsStateCompat()
    var sawDownload by remember { mutableStateOf(false) }
    LaunchedEffect(state) {
        if (state is UpdateState.Downloading) sawDownload = true
        else if (state is UpdateState.Ready && sawDownload && installWhenReady) { sawDownload = false; updater.install() }
        else sawDownload = false
    }
    val s = state
    val release = s.release() ?: return
    // While loading or installing the card stays (the user just started it); otherwise it can be put off.
    val busy = s is UpdateState.Downloading || s is UpdateState.Installing
    if (dismissible && !busy && dismissed >= release.versionCode) return
    val later: @Composable () -> Unit = {
        if (dismissible) TextButton(
            onClick = { dismissedVersion.value = release.versionCode },
            colors = ButtonDefaults.textButtonColors(contentColor = LocalContentColor.current),
        ) { Text("Später") }
    }
    when (s) {
        is UpdateState.Available -> Banner(modifier, Icons.Default.SystemUpdate, "Update verfügbar", details(release)) {
            Actions {
                later()
                Button(onClick = updater::install) {
                    Icon(Icons.Default.Download, null, Modifier.size(18.dp))
                    Text("Aktualisieren", Modifier.padding(start = 6.dp))
                }
            }
        }
        is UpdateState.NeedsPermission -> Banner(modifier, Icons.Outlined.Security, "Update verfügbar", details(release)) {
            Text("Android muss der App einmal erlauben, Apps zu installieren.", style = MaterialTheme.typography.bodySmall)
            Actions { later(); Button(onClick = updater::install) { Text("Erlauben") } }
        }
        is UpdateState.Downloading -> {
            val progress = s.progress
            val line = if (progress != null) "${(progress * 100).toInt()} %" + if (release.size > 0) " von ${megabytes(release.size)}" else "" else "Version ${release.versionName}"
            Banner(modifier, Icons.Default.Download, "Update wird geladen", line) {
                if (progress != null) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(), trackColor = track())
                else LinearProgressIndicator(Modifier.fillMaxWidth(), trackColor = track())
            }
        }
        is UpdateState.Ready -> Banner(modifier, Icons.Default.CheckCircle, "Update bereit", details(release)) {
            Actions { later(); Button(onClick = updater::install) { Text("Jetzt installieren") } }
        }
        is UpdateState.Installing -> Banner(modifier, Icons.Default.SystemUpdate, "Update wird installiert", "Die App wird dabei beendet.") {
            LinearProgressIndicator(Modifier.fillMaxWidth(), trackColor = track())
            Actions { TextButton(onClick = updater::install) { Text("Fortsetzen") } }
        }
        is UpdateState.Failed -> Banner(modifier, Icons.Default.ErrorOutline, "Update fehlgeschlagen", s.message.ifBlank { details(release) }, error = true) {
            Actions {
                later()
                TextButton(
                    onClick = updater::install,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onErrorContainer),
                ) { Text("Erneut versuchen") }
            }
        }
        else -> Unit
    }
}

private fun details(release: AppRelease) =
    if (release.size > 0) "Version ${release.versionName} · ${megabytes(release.size)}" else "Version ${release.versionName}"

private fun megabytes(bytes: Long): String {
    val tenths = (bytes * 10 + 524_288) / 1_048_576
    return "${tenths / 10},${tenths % 10} MB"
}

@Composable
private fun track() = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.2f)

@Composable
private fun Actions(content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
        content()
    }
}

@Composable
private fun Banner(
    modifier: Modifier,
    icon: ImageVector,
    title: String,
    subtitle: String,
    error: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val container = if (error) colors.errorContainer else colors.primaryContainer
    val onContainer = if (error) colors.onErrorContainer else colors.onPrimaryContainer
    Card(modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = container, contentColor = onContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(40.dp).background(if (error) colors.error else colors.primary, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(icon, null, tint = if (error) colors.onError else colors.onPrimary)
                }
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(subtitle, style = MaterialTheme.typography.bodySmall)
                }
            }
            content()
        }
    }
}
