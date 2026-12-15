package dev.welles.notes.feature.ideas.ui

import dev.welles.notes.core.model.ItemLink
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.welles.notes.core.ui.EmptyState
import dev.welles.notes.core.ui.ToolButton
import dev.welles.notes.feature.ideas.data.IdeaHistory
import dev.welles.notes.feature.ideas.data.IdeaRevision
import dev.welles.notes.feature.ideas.data.LineDiff
import dev.welles.notes.feature.ideas.data.RevisionTimes
import kotlinx.coroutines.launch

/**
 * The versions of an idea, newest first (online only). A chosen version shows what it changed against the one before
 * it; bringing it back makes it the newest version (nothing is wound back).
 */
@Composable
internal fun IdeaHistoryDialog(id: String, vm: IdeaEditorViewModel, onRestored: () -> Unit, onFailed: () -> Unit, onClose: () -> Unit) {
    var state by remember { mutableStateOf<HistoryState>(HistoryState.Loading) }
    var selected by remember { mutableStateOf(0) }
    var restoring by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val times = remember { RevisionTimes() }
    LaunchedEffect(id) { state = vm.revisions(id) }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    ToolButton(Icons.AutoMirrored.Filled.ArrowBack, "Zurück", onClose)
                    Text("Verlauf", style = MaterialTheme.typography.titleLarge)
                }
                when (val s = state) {
                    HistoryState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    is HistoryState.Failed -> EmptyState(Icons.Outlined.CloudOff, s.message)
                    HistoryState.NotYetSynced -> EmptyState(Icons.Outlined.CloudOff, "Noch nicht synchronisiert")
                    is HistoryState.Loaded -> {
                        val revisions = s.revisions
                        val current = IdeaHistory.current(revisions)
                        LazyColumn(Modifier.fillMaxWidth().weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            itemsIndexed(revisions, key = { _, r -> r.id }) { index, revision ->
                                val open = index == selected
                                Column(Modifier.widthIn(max = 720.dp).fillMaxWidth()) {
                                    RevisionRow(revision, times.label(revision.updatedAt), revision == current, open) { selected = index }
                                    if (open) {
                                        RevisionDiff(revision, IdeaHistory.before(revisions, index))
                                        if (revision != current) FilledTonalButton(
                                            onClick = {
                                                if (restoring) return@FilledTonalButton
                                                restoring = true
                                                scope.launch {
                                                    val ok = vm.restoreRevision(id, revision.id)
                                                    restoring = false
                                                    if (ok) onRestored() else onFailed()
                                                }
                                            },
                                            enabled = !restoring,
                                            modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 12.dp),
                                        ) { Text("Wiederherstellen") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RevisionRow(revision: IdeaRevision, time: String, current: Boolean, selected: Boolean, onClick: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .clickable(role = Role.Tab, onClick = onClick).semantics { this.selected = selected }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(time, style = MaterialTheme.typography.bodyLarge)
        Text(revision.authorLabel, style = MaterialTheme.typography.bodyMedium, color = muted, modifier = Modifier.weight(1f))
        when {
            revision.lost -> Text("überschrieben", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
            current -> Text("aktuell", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
    }
}

/** Title and text of [revision] against [before], line by line: removed lines struck through on red, added ones on green. */
@Composable
private fun RevisionDiff(revision: IdeaRevision, before: IdeaRevision?) {
    // Links as the editor shows them: [[Titel]], without their ids.
    val lines = remember(revision.id, before?.id) {
        LineDiff.compare(ItemLink.shorten(before?.content ?: "", mutableMapOf()), ItemLink.shorten(revision.content, mutableMapOf()))
    }
    val removed = Color(0x33E53935)
    val added = Color(0x3343A047)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        if (revision.title != before?.title) {
            before?.title?.let { Text(it, style = MaterialTheme.typography.titleMedium, textDecoration = TextDecoration.LineThrough, modifier = Modifier.background(removed)) }
            Text(revision.title ?: "(ohne Titel)", style = MaterialTheme.typography.titleMedium, modifier = Modifier.background(added))
        } else revision.title?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
        for (line in lines) {
            val (background, decoration) = when (line.kind) {
                LineDiff.Kind.Same -> Color.Transparent to null
                LineDiff.Kind.Removed -> removed to TextDecoration.LineThrough
                LineDiff.Kind.Added -> added to null
            }
            Text(line.text.ifEmpty { " " }, style = MaterialTheme.typography.bodyMedium, textDecoration = decoration, modifier = Modifier.fillMaxWidth().background(background))
        }
    }
}
