package dev.welles.notes.desktop

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.welles.notes.core.data.LocalSetting
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.core.ui.FormColumn
import dev.welles.notes.core.ui.Navigator
import dev.welles.notes.core.ui.NoteColors
import dev.welles.notes.core.ui.SettingsSection
import dev.welles.notes.core.ui.SettingsStatus
import dev.welles.notes.core.ui.installedFontFamilies
import dev.welles.notes.core.ui.installedFontFamily
import dev.welles.notes.core.ui.MarkdownContent
import dev.welles.notes.feature.stickies.ui.StickyPaper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The font of the stickies on this desktop (local, not synced): a family name, or none for the app's text font.
 * [initial]: the stored name read at start, so the first windows already have it.
 */
class StickyFontSetting(private val settings: LocalSettingsDao, scope: CoroutineScope, initial: String?) {
    /** The stored family name; null → default. */
    val name: StateFlow<String?> = settings.observe(KEY).map { it?.trim()?.ifEmpty { null } }
        .catch { }.stateIn(scope, SharingStarted.Eagerly, initial)

    /** The font to use; null when unset or not installed (then the default). */
    val family = name.map { it?.let(::installedFontFamily) }.stateIn(scope, SharingStarted.Eagerly, initial?.let(::installedFontFamily))

    suspend fun set(name: String?) {
        val n = name?.trim()?.ifEmpty { null }
        if (n == null) settings.remove(KEY) else settings.put(LocalSetting(KEY, n))
    }

    companion object {
        const val KEY = "desktop.stickyFont"
    }
}

/** "Sticky-Schrift" in the settings: a family for the sticky text, or empty for the default. */
class StickyFontSection(private val setting: StickyFontSetting) : SettingsSection {
    override val order = 40
    override val key = "stickyFont"
    override val title = "Sticky-Schrift"
    override val icon = Icons.Outlined.TextFields

    @Composable
    override fun status(): SettingsStatus {
        val name by setting.name.collectAsState()
        val family by setting.family.collectAsState()
        val n = name
        return when {
            n == null -> SettingsStatus("Standard")
            family == null -> SettingsStatus("„$n“ ist nicht installiert", alert = true)
            else -> SettingsStatus(n)
        }
    }

    @Composable
    override fun Content(navigator: Navigator) {
        val scope = rememberCoroutineScope()
        val saved by setting.name.collectAsState()
        var input by remember { mutableStateOf(saved.orEmpty()) }
        LaunchedEffect(saved) { input = saved.orEmpty() }
        // Looked up in the background: one fontconfig match per family.
        val all by produceState(emptyList<String>()) { value = withContext(Dispatchers.IO) { installedFontFamilies() } }
        val typed = input.trim()
        val family = remember(typed) { installedFontFamily(typed) }
        val matches = remember(typed, all) {
            if (typed.isEmpty()) emptyList() else all.filter { it.contains(typed, ignoreCase = true) && !it.equals(typed, ignoreCase = true) }.take(8)
        }
        fun save(name: String?) = scope.launch { setting.set(name) }

        FormColumn {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Schriftart für den Text der Stickies auf diesem Rechner. Leer lassen für die Standardschrift. " +
                        "Ligaturen erscheinen, wenn die Schrift sie hat (z. B. Fira Code, JetBrains Mono, Cascadia Code).",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    input, { input = it },
                    label = { Text("Schriftart") },
                    placeholder = { Text("Standard") },
                    singleLine = true,
                    isError = typed.isNotEmpty() && family == null,
                    supportingText = if (typed.isNotEmpty() && family == null) ({ Text("Nicht installiert") }) else null,
                    modifier = Modifier.fillMaxWidth(),
                )
                matches.forEach { m ->
                    Text(
                        m, style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.fillMaxWidth().clickable { input = m }.padding(vertical = 6.dp, horizontal = 4.dp),
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Button(
                        onClick = { save(typed) },
                        enabled = (typed.isEmpty() || family != null) && typed != saved.orEmpty(),
                    ) { Text("Übernehmen") }
                    OutlinedButton(onClick = { input = ""; save(null) }, enabled = saved != null) { Text("Standard") }
                }
                Text("Vorschau", style = MaterialTheme.typography.titleSmall)
                StickyPaper(color = "yellow", fold = 0.dp, elevation = 0.dp) {
                    val style = TextStyle(color = NoteColors.text, fontSize = 14.sp, fontFamily = family ?: MaterialTheme.typography.bodyMedium.fontFamily)
                    MarkdownContent(PREVIEW, Modifier.padding(12.dp), style = style)
                }
            }
        }
    }

    private companion object {
        const val PREVIEW = "# Überschrift\n- **fett**, *kursiv*, `Code`\n- [ ] Aufgabe\nfi fl ffi -> => ==> != <= >= === www"
    }
}
