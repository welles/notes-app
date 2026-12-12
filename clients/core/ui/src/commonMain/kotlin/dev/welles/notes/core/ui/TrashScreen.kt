package dev.welles.notes.core.ui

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
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.welles.notes.core.data.Trash
import dev.welles.notes.core.data.TrashEntry
import dev.welles.notes.core.data.TrashRestore
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel

/** Route of the trash in every app's shell. */
const val ROUTE_TRASH = "trash"

class TrashViewModel(private val trash: Trash) : ViewModel() {
    /** Null while loading. The 30 days are counted anew whenever the screen is shown again (see [Trash.entries]). */
    val entries: StateFlow<List<TrashEntry>?> = trash.entries().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun daysLeft(entry: TrashEntry) = trash.daysLeft(entry.deletedAt)

    fun restore(entry: TrashEntry, onResult: (TrashRestore) -> Unit) = viewModelScope.launch { onResult(trash.restore(entry.entityType, entry.id)) }
}

/** What was deleted in the last 30 days, newest first, each with "Wiederherstellen". */
@Composable
fun TrashScreen(vm: TrashViewModel = koinViewModel()) {
    val entries by vm.entries.collectAsStateCompat()
    val snackbar = LocalSnackbar.current
    val scope = LocalAppScope.current ?: rememberCoroutineScope()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val days = Trash.RETENTION.inWholeDays

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(Modifier.widthIn(max = 640.dp).fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
            val list = entries
            if (list != null && list.isEmpty()) item(key = "empty") {
                EmptyState(Icons.Outlined.Delete, "Papierkorb ist leer · Gelöschtes bleibt $days Tage hier", Modifier.fillParentMaxHeight(0.6f), scrollable = false)
            }
            if (!list.isNullOrEmpty()) item(key = "hint") {
                Text(
                    "Gelöschtes bleibt $days Tage hier und kann wiederhergestellt werden.",
                    Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = muted,
                )
            }
            items(list.orEmpty(), key = { "${it.entityType}/${it.id}" }) { entry ->
                val name = entry.title.ifBlank { entry.kind }
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                        Text(entry.title.ifBlank { "Ohne Titel" }, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            listOfNotNull(entry.kind, entry.context, entry.detail).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    val left = vm.daysLeft(entry)
                    Text(if (left == 1) "noch 1 Tag" else "noch $left Tage", Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.labelSmall, color = muted)
                    ToolButton(Icons.Outlined.RestoreFromTrash, "$name wiederherstellen", {
                        vm.restore(entry) { result ->
                            scope.launch {
                                snackbar.currentSnackbarData?.dismiss()
                                snackbar.showSnackbar(
                                    when (result) {
                                        TrashRestore.Restored -> "$name wiederhergestellt" + (entry.context?.let { " · in $it" } ?: "")
                                        TrashRestore.NotInTrash -> "$name ist nicht mehr im Papierkorb"
                                        is TrashRestore.Blocked -> result.reason
                                    },
                                )
                            }
                        }
                    })
                }
            }
        }
    }
}
