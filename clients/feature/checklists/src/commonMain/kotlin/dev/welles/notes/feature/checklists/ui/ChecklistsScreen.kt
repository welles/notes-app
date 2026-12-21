package dev.welles.notes.feature.checklists.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAddCheck
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.welles.notes.core.ui.EmptyState
import dev.welles.notes.core.ui.LocalAppScope
import dev.welles.notes.core.ui.LocalSnackbar
import dev.welles.notes.core.ui.Navigator
import dev.welles.notes.core.ui.SectionLabel
import dev.welles.notes.core.ui.ToolButton
import dev.welles.notes.core.ui.collectAsStateCompat
import dev.welles.notes.feature.checklists.ChecklistsAppIcon
import dev.welles.notes.feature.checklists.data.RunSummary
import dev.welles.notes.feature.checklists.data.Template
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel

/** Runs (most recently started first, with progress), then the templates in their own order. */
@Composable
fun ChecklistsScreen(navigator: Navigator) {
    val vm: ChecklistsViewModel = koinViewModel()
    val overview by vm.overview.collectAsStateCompat()
    var asking by remember { mutableStateOf<Ask?>(null) }
    val snackbar = LocalSnackbar.current
    val appScope = LocalAppScope.current

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { asking = Ask.NewTemplate }) {
                Icon(Icons.Filled.Add, null)
                Spacer(Modifier.width(6.dp))
                Text("Neue Vorlage")
            }
            TextButton(onClick = { asking = Ask.EmptyRun }) {
                Icon(Icons.AutoMirrored.Outlined.PlaylistAddCheck, null)
                Spacer(Modifier.width(6.dp))
                Text("Leerer Lauf")
            }
        }
        val o = overview
        when {
            o == null -> Unit
            o.runs.isEmpty() && o.templates.isEmpty() -> EmptyState(ChecklistsAppIcon, "Keine Checklisten", tint = Color.Unspecified)
            else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
                if (o.runs.isNotEmpty()) {
                    item { SectionLabel("Läufe", Modifier.padding(start = 4.dp, top = 8.dp, bottom = 6.dp)) }
                    items(o.runs, key = { "run-" + it.run.id }) { RunCard(it) { navigator.navigate(runRoute(it.run.id)) } }
                }
                if (o.templates.isNotEmpty()) {
                    item { SectionLabel("Vorlagen", Modifier.padding(start = 4.dp, top = 16.dp, bottom = 6.dp)) }
                    items(o.templates, key = { "template-" + it.id }) { t ->
                        TemplateCard(t, onOpen = { navigator.navigate(templateRoute(t.id)) }, onStart = { asking = Ask.Start(t) })
                    }
                }
            }
        }
    }

    when (val a = asking) {
        null -> Unit
        Ask.NewTemplate -> NameDialog("Neue Vorlage", "", "Anlegen", { name ->
            asking = null
            vm.createTemplate(name) { navigator.navigate(templateRoute(it)) }
        }, { asking = null })
        Ask.EmptyRun -> NameDialog("Leerer Lauf", "Checkliste", "Anlegen", { name ->
            asking = null
            vm.createEmptyRun(name) { navigator.navigate(runRoute(it)) }
        }, { asking = null })
        is Ask.Start -> NameDialog("Lauf starten", a.template.title, "Starten", { name ->
            asking = null
            vm.startRun(a.template.id, name) { run ->
                if (run != null) navigator.navigate(runRoute(run))
                else appScope?.launch { snackbar.showSnackbar("Diese Vorlage gibt es nicht mehr") }
            }
        }, { asking = null })
    }
}

private sealed interface Ask {
    data object NewTemplate : Ask
    data object EmptyRun : Ask
    data class Start(val template: Template) : Ask
}

@Composable
private fun RunCard(summary: RunSummary, onOpen: () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp).clickable(role = Role.Button, onClick = onOpen),
    ) {
        Row(Modifier.heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            ChecklistSymbol(summary.run.icon, 28.dp)
            Spacer(Modifier.width(12.dp))
            Text(summary.run.title, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(start = 8.dp)) {
                Text("${summary.checked}/${summary.total}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Box(Modifier.width(48.dp).padding(top = 4.dp)) {
                    LinearProgressIndicator(progress = { if (summary.total == 0) 0f else summary.checked.toFloat() / summary.total }, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun TemplateCard(template: Template, onOpen: () -> Unit, onStart: () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp).clickable(role = Role.Button, onClick = onOpen),
    ) {
        Row(Modifier.heightIn(min = 56.dp).padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            ChecklistSymbol(template.icon, 28.dp)
            Spacer(Modifier.width(12.dp))
            Text(template.title, Modifier.weight(1f).widthIn(min = 0.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
            ToolButton(Icons.Outlined.PlayArrow, "${template.title}: Lauf starten", onStart)
        }
    }
}
