package dev.welles.notes.feature.tasks.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.welles.notes.core.ui.EmptyState
import dev.welles.notes.core.ui.LocalAppScope
import dev.welles.notes.core.ui.LocalSnackbar
import dev.welles.notes.core.ui.SectionLabel
import dev.welles.notes.core.ui.ToolButton
import dev.welles.notes.core.ui.collectAsStateCompat
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel

/** Completed tasks of the active context, newest first: unticking reopens one, the bin deletes it (with "Rückgängig"). */
@Composable
fun DoneScreen(vm: DoneViewModel = koinViewModel()) {
    val tasks by vm.tasks.collectAsStateCompat()
    val snackbar = LocalSnackbar.current
    val scope = LocalAppScope.current ?: rememberCoroutineScope()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(Modifier.widthIn(max = 640.dp).fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
            item(key = "title") { SectionLabel("Erledigt", Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp)) }
            val list = tasks
            if (list != null && list.isEmpty()) item(key = "empty") {
                EmptyState(Icons.Outlined.DoneAll, "Nichts erledigt", Modifier.fillParentMaxHeight(0.6f), scrollable = false)
            }
            items(list.orEmpty(), key = { it.id }) { task ->
                val color = PriorityColors.of(task.priority)
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = true,
                        onCheckedChange = { vm.reopen(task) },
                        colors = CheckboxDefaults.colors(checkedColor = color, uncheckedColor = color),
                        modifier = Modifier.semantics { contentDescription = "${task.title} wieder öffnen" },
                    )
                    TaskSymbol(task.icon, 24.dp, Modifier.padding(end = 8.dp))
                    Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                        Text(task.title, style = MaterialTheme.typography.bodyLarge, color = muted, textDecoration = TextDecoration.LineThrough, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        descriptionPreview(task.description)?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    ToolButton(Icons.Outlined.Delete, "Löschen", {
                        vm.delete(task)
                        scope.launch {
                            snackbar.currentSnackbarData?.dismiss()
                            val r = snackbar.showSnackbar("${task.title} gelöscht", "Rückgängig", duration = SnackbarDuration.Short)
                            if (r == SnackbarResult.ActionPerformed) vm.restore(task.id)
                        }
                    }, tint = muted)
                }
            }
        }
    }
}
