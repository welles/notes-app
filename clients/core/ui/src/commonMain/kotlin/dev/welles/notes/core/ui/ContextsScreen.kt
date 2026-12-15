package dev.welles.notes.core.ui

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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.StickyNote2
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/**
 * Manage contexts. One row each: [grip] [colour] [name] [count] [✓ active] [⋮: Umbenennen, Alles verschieben …, Löschen].
 * Drag the grip to reorder; deleting is immediate with "Rückgängig". [moduleIcon]: the app icon of the module whose
 * entries are counted (in its colours), else a neutral icon.
 */
@Composable
fun ContextsScreen(moduleIcon: ImageVector? = null) {
    val vm: ContextsViewModel = koinViewModel()
    val rows by vm.rows.collectAsStateCompat()
    val active = LocalActiveContext.current
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    var newName by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf<ContextsViewModel.Row?>(null) }
    var movingFrom by remember { mutableStateOf<ContextsViewModel.Row?>(null) }

    fun show(message: String, undo: (() -> Unit)? = null) = scope.launch {
        snackbar.currentSnackbarData?.dismiss()
        val result = snackbar.showSnackbar(message, actionLabel = undo?.let { "Rückgängig" }, duration = SnackbarDuration.Short)
        if (result == SnackbarResult.ActionPerformed) undo?.invoke()
    }

    // Local order while dragging; stored on drop.
    var order by remember { mutableStateOf(rows) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(rows) { if (!dragging) order = rows }
    val listState = rememberLazyListState()
    val reorder = rememberReorderableLazyListState(listState) { from, to ->
        val f = order.indexOfFirst { it.context.id == from.key }
        val t = order.indexOfFirst { it.context.id == to.key }
        if (f >= 0 && t >= 0) order = order.toMutableList().apply { add(t, removeAt(f)) }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(Modifier.widthIn(max = 640.dp).fillMaxSize(), state = listState, contentPadding = PaddingValues(vertical = 8.dp)) {
            items(order, key = { it.context.id }) { row ->
                ReorderableItem(reorder, key = row.context.id) { isDragging ->
                    Surface(tonalElevation = if (isDragging) 4.dp else 0.dp, shadowElevation = if (isDragging) 4.dp else 0.dp) {
                        ContextRow(
                            moduleIcon = moduleIcon,
                            row = row,
                            isActive = row.context.id == active.id,
                            grip = Modifier.draggableHandle(
                                onDragStarted = { dragging = true },
                                onDragStopped = { dragging = false; vm.reorder(order.map { it.context.id }) },
                            ).semantics {
                                // Screen readers and keyboards cannot drag: the same move as actions.
                                val i = order.indexOf(row)
                                customActions = listOfNotNull(
                                    if (i > 0) CustomAccessibilityAction("Nach oben") { vm.reorder(order.map { it.context.id }.toMutableList().apply { add(i - 1, removeAt(i)) }); true } else null,
                                    if (i in 0 until order.lastIndex) CustomAccessibilityAction("Nach unten") { vm.reorder(order.map { it.context.id }.toMutableList().apply { add(i + 1, removeAt(i)) }); true } else null,
                                )
                            },
                            onColor = { vm.setColor(row.context.id, it) },
                            onRename = { renaming = row },
                            onMoveAll = { movingFrom = row },
                            onDelete = {
                                vm.delete(row.context.id) { ok ->
                                    if (ok) show("${row.context.name} gelöscht") { vm.restore(row.context.id) } else show("Kontext nicht leer")
                                }
                            },
                        )
                    }
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(newName, { newName = it }, label = { Text("Neuer Kontext") }, singleLine = true, modifier = Modifier.weight(1f))
                    Button(onClick = { vm.create(newName); newName = "" }, enabled = newName.isNotBlank()) { Text("Anlegen") }
                }
            }
        }
    }

    renaming?.let { row ->
        var name by remember(row) { mutableStateOf(row.context.name) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Umbenennen") },
            text = { OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    if (name.trim() != row.context.name) vm.rename(row.context.id, name)
                    renaming = null
                }, enabled = name.isNotBlank()) { Text("Fertig") }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Abbrechen") } },
        )
    }

    movingFrom?.let { from ->
        MoveToContextDialog(rows.map { it.context }, exclude = from.context.id, title = "Alles verschieben nach …",
            onPick = { vm.moveAll(from.context.id, it); movingFrom = null; show("Alles verschoben") }, onDismiss = { movingFrom = null })
    }
}

@Composable
private fun ContextRow(
    moduleIcon: ImageVector?,
    row: ContextsViewModel.Row,
    isActive: Boolean,
    grip: Modifier,
    onColor: (String) -> Unit,
    onRename: () -> Unit,
    onMoveAll: () -> Unit,
    onDelete: () -> Unit,
) {
    var colors by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    Column {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            // One node with the description and the move actions (otherwise TalkBack focuses only the icon).
            Box(grip.size(48.dp).semantics(mergeDescendants = true) { contentDescription = "Verschieben" }, contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.DragIndicator, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Box {
                Box(Modifier.size(48.dp).clickable(role = Role.Button, onClickLabel = "Farbe") { colors = true }.semantics { contentDescription = "Farbe" }, contentAlignment = Alignment.Center) {
                    ColorDot(NoteColors.accent(row.context.color), size = 16)
                }
                DropdownMenu(colors, { colors = false }) {
                    ColorRow(row.context.color, { onColor(it); colors = false }, accent = true, modifier = Modifier.padding(horizontal = 8.dp).widthIn(max = 48.dp * 7))
                }
            }
            Text(
                row.context.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).clickable(onClickLabel = "Umbenennen", onClick = onRename).padding(vertical = 12.dp, horizontal = 4.dp),
            )
            if (moduleIcon != null) Icon(moduleIcon, null, Modifier.size(16.dp), tint = Color.Unspecified)
            else Icon(Icons.Outlined.StickyNote2, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(4.dp))
            Text("${row.count}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                if (isActive) Icon(Icons.Filled.Check, "aktiv", tint = MaterialTheme.colorScheme.primary)
            }
            Box {
                ToolButton(Icons.Filled.MoreVert, "Mehr", { menu = true })
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem(text = { Text("Umbenennen") }, leadingIcon = { Icon(Icons.Outlined.Edit, null) }, onClick = { menu = false; onRename() })
                    DropdownMenuItem(text = { Text("Alles verschieben …") }, leadingIcon = { Icon(Icons.Outlined.DriveFileMove, null) },
                        enabled = row.count > 0, onClick = { menu = false; onMoveAll() })
                    DropdownMenuItem(text = { Text("Löschen") }, leadingIcon = { Icon(Icons.Outlined.Delete, null) },
                        enabled = !row.context.isDefault, onClick = { menu = false; onDelete() })
                }
            }
        }
        HorizontalDivider(Modifier.padding(start = 48.dp))
    }
}
