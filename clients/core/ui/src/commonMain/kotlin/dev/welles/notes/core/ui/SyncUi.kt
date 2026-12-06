package dev.welles.notes.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.SyncProblem
import androidx.compose.material.icons.outlined.SystemUpdateAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.welles.notes.core.sync.AppUpdater
import dev.welles.notes.core.sync.QrScanner
import dev.welles.notes.core.sync.ServerConfig
import dev.welles.notes.core.sync.SyncController
import dev.welles.notes.core.sync.SyncStatus
import dev.welles.notes.core.sync.SyncUiState
import dev.welles.notes.core.sync.UpdateState
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.compose.getKoin

const val SETTINGS_CONNECTION = "connection"
const val SETTINGS_APP = "app"

/**
 * The one status icon of the top bar. All well: nothing. Sync longer than a second: spinner. Otherwise one icon for
 * the most important problem (credentials, sync error, update needed, offline, update available); a tap opens a
 * popover with the details and "Jetzt synchronisieren".
 */
class StatusSlot(private val controller: SyncController) : TopBarAction {
    private data class Look(val icon: ImageVector, val label: String, val tint: Color, val alert: Boolean)

    @Composable
    override fun Content(navigator: Navigator) {
        val state by controller.state.collectAsStateCompat()
        val koin = getKoin()
        val updater = remember { koin.getOrNull<AppUpdater>() }
        val update = updater?.state?.collectAsStateCompat()?.value
        val status = state.status
        val colors = MaterialTheme.colorScheme
        val release = update?.release()
        val look = when {
            status is SyncStatus.Failed && status.credentials -> Look(Icons.Outlined.Key, "Zugangsdaten prüfen", colors.error, true)
            status is SyncStatus.Failed && !status.offline -> Look(Icons.Outlined.SyncProblem, "Sync-Fehler", colors.error, true)
            status == SyncStatus.UpdateRequired -> Look(Icons.Outlined.SystemUpdateAlt, "Update nötig", colors.error, true)
            update is UpdateState.Failed && release != null -> Look(Icons.Outlined.SystemUpdateAlt, "Update fehlgeschlagen", colors.error, true)
            status is SyncStatus.Failed -> Look(Icons.Outlined.CloudOff, "Offline", colors.onSurfaceVariant, false)
            release != null || state.updateRecommended -> Look(Icons.Outlined.SystemUpdateAlt, "Update verfügbar", colors.primary, false)
            else -> null
        }

        // A retry (Syncing) must not hide the problem or close an open popover: keep the last problem until it is solved.
        var lastProblem by remember { mutableStateOf<Look?>(null) }
        SideEffect {
            if (look != null) lastProblem = look
            else if (status != SyncStatus.Syncing) lastProblem = null
        }
        val shownLook = look ?: lastProblem.takeIf { status == SyncStatus.Syncing }

        var slow by remember { mutableStateOf(false) }
        LaunchedEffect(status == SyncStatus.Syncing) {
            slow = false
            if (status == SyncStatus.Syncing) { delay(1000); slow = true }
        }

        if (shownLook == null) {
            if (slow && status == SyncStatus.Syncing) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            }
            return
        }
        var open by remember { mutableStateOf(false) }
        Box {
            BadgedBox(badge = {
                if (status is SyncStatus.Failed && status.offline && state.pending > 0) Badge(Modifier.padding(top = 10.dp, end = 10.dp)) { Text("${state.pending}") }
            }) {
                ToolButton(shownLook.icon, shownLook.label, { open = true }, tint = shownLook.tint)
            }
            DropdownMenu(open, { open = false }, Modifier.widthIn(min = 240.dp, max = 320.dp)) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(shownLook.label, style = MaterialTheme.typography.titleSmall, color = if (shownLook.alert) colors.error else colors.onSurface)
                    for (line in detailLines(state, release?.let { "Version ${it.versionName}" })) {
                        Text(line, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                }
                HorizontalDivider()
                DropdownMenuItem(text = { Text("Jetzt synchronisieren") }, leadingIcon = { Icon(Icons.Outlined.Sync, null) },
                    onClick = { open = false; controller.requestSync() }, enabled = status != SyncStatus.NotConfigured)
                DropdownMenuItem(text = { Text("Verbindung …") }, leadingIcon = { Icon(Icons.Outlined.Cloud, null) },
                    onClick = { open = false; navigator.navigate(settingsRoute(SETTINGS_CONNECTION)) })
                if (updater != null && (release != null || status == SyncStatus.UpdateRequired)) DropdownMenuItem(
                    text = { Text("App …") }, leadingIcon = { Icon(Icons.Outlined.SystemUpdateAlt, null) },
                    onClick = { open = false; navigator.navigate(settingsRoute(SETTINGS_APP)) },
                )
            }
        }
    }

    private fun detailLines(state: SyncUiState, update: String?): List<String> = buildList {
        val failed = state.status as? SyncStatus.Failed
        if (failed != null && !failed.offline && failed.message.isNotBlank()) add(failed.message)
        state.lastSync?.let { add("Zuletzt ${formatTime(it)}") }
        if (state.pending > 0) add("${state.pending} nicht übertragen")
        if (state.waitingForServer > 0) add("${state.waitingForServer} warten auf Server-Update")
        update?.let { add("$it verfügbar") }
    }
}

internal fun UpdateState.release() = when (this) {
    is UpdateState.Available -> release
    is UpdateState.NeedsPermission -> release
    is UpdateState.Downloading -> release
    is UpdateState.Ready -> release
    is UpdateState.Installing -> release
    is UpdateState.Failed -> release
    else -> null
}

private fun host(url: String) = url.substringAfter("://").substringBefore('/')

private fun Throwable.text() = message?.takeIf { it.isNotBlank() } ?: this::class.simpleName ?: "Unbekannter Fehler"

/** Settings › Verbindung: connect by QR code or pasted configuration, fields under "Manuell"; once connected a summary. */
class ConnectionSection(private val controller: SyncController) : SettingsSection {
    override val order = 10
    override val key = SETTINGS_CONNECTION
    override val title = "Verbindung"
    override val icon = Icons.Outlined.Cloud

    private data class Outcome(val text: String, val ok: Boolean)
    private data class Loaded(val config: ServerConfig?)

    @Composable
    override fun status(): SettingsStatus {
        val state by controller.state.collectAsStateCompat()
        val config by produceState<ServerConfig?>(null, state.status) { value = controller.loadCredentials() }
        val s = state.status
        return when {
            s == SyncStatus.NotConfigured -> SettingsStatus("Nicht eingerichtet", alert = true)
            s is SyncStatus.Failed && s.credentials -> SettingsStatus("Zugangsdaten prüfen", alert = true)
            s is SyncStatus.Failed && !s.offline -> SettingsStatus("Sync-Fehler", alert = true)
            s is SyncStatus.Failed -> SettingsStatus("Offline")
            else -> SettingsStatus(config?.let { "Verbunden · ${host(it.url)}" } ?: "Verbunden")
        }
    }

    @Composable
    override fun Content(navigator: Navigator) {
        val state by controller.state.collectAsStateCompat()
        val scanner: QrScanner? = getKoin().getOrNull()
        val scope = rememberCoroutineScope()
        var reload by remember { mutableIntStateOf(0) }
        val loaded by produceState<Loaded?>(null, reload) { value = Loaded(controller.loadCredentials()) }
        val saved = loaded?.config
        var editing by remember { mutableStateOf(false) }
        var manual by remember { mutableStateOf(false) }
        var url by remember { mutableStateOf(ServerConfig.DEFAULT_URL) }
        var clientId by remember { mutableStateOf("") }
        var secret by remember { mutableStateOf("") }
        var outcome by remember { mutableStateOf<Outcome?>(null) }
        var pasting by remember { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }

        LaunchedEffect(saved) { saved?.let { url = it.url; clientId = it.clientId; secret = it.clientSecret } }

        fun connect(config: ServerConfig) {
            url = config.url; clientId = config.clientId; secret = config.clientSecret
            scope.launch {
                busy = true
                val result = controller.testConnection(config)
                // A first setup is kept even offline (it syncs later); changing a working connection needs a successful test.
                if (result.isSuccess || !editing) controller.saveCredentials(config)
                outcome = result.fold({ Outcome(it, true) }, { Outcome(it.text(), false) })
                busy = false
                reload++
                if (result.isSuccess) { editing = false; manual = false }
            }
        }

        val current = saved
        if (loaded == null) return
        FormColumn {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (current != null && state.status != SyncStatus.NotConfigured && !editing) {
                    val s = state.status
                    val offline = s is SyncStatus.Failed && s.offline
                    val ok = s !is SyncStatus.Failed
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            if (ok) Icons.Filled.CheckCircle else if (offline) Icons.Outlined.CloudOff else Icons.Outlined.SyncProblem, null,
                            tint = if (ok) MaterialTheme.colorScheme.primary else if (offline) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                        )
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(host(current.url), style = MaterialTheme.typography.titleMedium)
                            Text(statusText(state), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (state.pending > 0) Text("${state.pending} nicht übertragen", style = MaterialTheme.typography.bodySmall)
                    if (state.waitingForServer > 0) Text("${state.waitingForServer} warten auf Server-Update", style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Button(onClick = controller::requestSync, enabled = s != SyncStatus.Syncing) { Text("Jetzt synchronisieren") }
                        OutlinedButton(onClick = { editing = true; outcome = null }) { Text("Ändern") }
                    }
                } else {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (scanner != null) Button(onClick = {
                            scope.launch {
                                val text = try {
                                    scanner.scan()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Throwable) {
                                    outcome = Outcome("QR-Scanner: ${e.text()}", false)
                                    null
                                } ?: return@launch
                                ServerConfig.parseSetupJson(text)?.let(::connect) ?: run { outcome = Outcome("QR-Code passt nicht", false) }
                            }
                        }, enabled = !busy) {
                            Icon(Icons.Outlined.QrCodeScanner, null, Modifier.size(ButtonDefaults.IconSize))
                            Text("QR-Code scannen", Modifier.padding(start = 8.dp))
                        }
                        val paste = @Composable {
                            Icon(Icons.Outlined.ContentPaste, null, Modifier.size(ButtonDefaults.IconSize))
                            Text("Einfügen", Modifier.padding(start = 8.dp))
                        }
                        if (scanner != null) OutlinedButton(onClick = { pasting = true }, enabled = !busy) { paste() }
                        else Button(onClick = { pasting = true }, enabled = !busy) { paste() }
                    }
                    TextButton(onClick = { manual = !manual }) {
                        Text("Manuell")
                        Icon(if (manual) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null)
                    }
                    if (manual) {
                        OutlinedTextField(url, { url = it }, label = { Text("Server-URL") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                        OutlinedTextField(clientId, { clientId = it }, label = { Text("CF-Access-Client-ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(secret, { secret = it }, label = { Text("CF-Access-Client-Secret") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                            visualTransformation = PasswordVisualTransformation())
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Button(onClick = { connect(ServerConfig(url, clientId, secret)) }, enabled = !busy && url.isNotBlank()) { Text("Verbinden") }
                            OutlinedButton(onClick = {
                                scope.launch {
                                    busy = true
                                    outcome = controller.testConnection(ServerConfig(url, clientId, secret)).fold({ Outcome(it, true) }, { Outcome(it.text(), false) })
                                    busy = false
                                }
                            }, enabled = !busy && url.isNotBlank()) { Text("Testen") }
                        }
                    }
                    if (editing) TextButton(onClick = { editing = false; manual = false; outcome = null }) { Text("Abbrechen") }
                }
                if (busy) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                outcome?.let {
                    Text(it.text, style = MaterialTheme.typography.bodySmall, color = if (it.ok) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
                }
            }
        }

        if (pasting) {
            var json by remember { mutableStateOf("") }
            var invalid by remember { mutableStateOf(false) }
            AlertDialog(
                onDismissRequest = { pasting = false },
                title = { Text("Konfiguration einfügen") },
                text = {
                    OutlinedTextField(
                        json, { json = it; invalid = false }, label = { Text("JSON") }, minLines = 4, modifier = Modifier.fillMaxWidth(),
                        isError = invalid, supportingText = { if (invalid) Text("Kein gültiges JSON") },
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        val config = ServerConfig.parseSetupJson(json)
                        if (config != null) { pasting = false; connect(config) } else invalid = true
                    }, enabled = json.isNotBlank()) { Text("Verbinden") }
                },
                dismissButton = { TextButton(onClick = { pasting = false }) { Text("Abbrechen") } },
            )
        }
    }

    private fun statusText(state: SyncUiState): String = when (val s = state.status) {
        SyncStatus.NotConfigured -> "Nicht eingerichtet"
        SyncStatus.Syncing -> "Synchronisiere …"
        SyncStatus.UpdateRequired -> "Update nötig · Sync pausiert"
        is SyncStatus.Failed -> when {
            s.offline -> "Offline"
            s.credentials -> "Zugangsdaten prüfen"
            else -> s.message.ifBlank { "Sync-Fehler" }
        }
        else -> state.lastSync?.let { "Zuletzt ${formatTime(it)}" } ?: "Noch nicht synchronisiert"
    }
}

/** "2026-11-20T10:05:00.000Z" → local "20.11.2026 11:05". */
internal fun formatTime(iso: String): String = runCatching {
    val local = kotlin.time.Instant.parse(iso).toLocalDateTimeString()
    local
}.getOrDefault(iso)

internal expect fun kotlin.time.Instant.toLocalDateTimeString(): String
