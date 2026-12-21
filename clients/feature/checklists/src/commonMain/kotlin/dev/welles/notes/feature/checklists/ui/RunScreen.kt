package dev.welles.notes.feature.checklists.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ListAlt
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.IndeterminateCheckBox
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.BookmarkRemove
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.IndeterminateCheckBox
import androidx.compose.material.icons.outlined.SaveAs
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.welles.notes.core.ui.EmptyState
import dev.welles.notes.core.ui.LocalAppScope
import dev.welles.notes.core.ui.LocalSnackbar
import dev.welles.notes.core.ui.Navigator
import dev.welles.notes.core.ui.ToolButton
import dev.welles.notes.core.ui.collectAsStateCompat
import dev.welles.notes.feature.checklists.ChecklistsAppIcon
import dev.welles.notes.feature.checklists.data.ChecklistStates
import dev.welles.notes.feature.checklists.data.Group
import dev.welles.notes.feature.checklists.data.Item
import dev.welles.notes.feature.checklists.data.Parent
import dev.welles.notes.feature.checklists.data.RunTree
import dev.welles.notes.feature.checklists.data.Section
import dev.welles.notes.feature.checklists.data.Tick
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel

/**
 * One run to tick off. Tap = done or open again, long press = does not apply; swipe right = done, left = does not apply
 * (a ticked point swiped either way is open again). Every tick can be undone from the snackbar.
 */
@Composable
fun RunScreen(id: String, navigator: Navigator) {
    val vm: ChecklistViewModel = koinViewModel()
    val flow: Flow<RunTree?> = remember(id) { vm.run(id) }
    val loaded = remember(id) { mutableStateOf(false) }
    val tree = flowState(flow) { loaded.value = true }
    val hideChecked by vm.hideChecked.collectAsStateCompat()
    var dialog by remember { mutableStateOf<RunDialog?>(null) }
    var alsoInTemplate by remember { mutableStateOf(true) }
    val collapsed = remember { mutableStateListOf<String>() }
    // Ticked here a moment ago: still shown while ticked points are hidden.
    // id → the tick that keeps it: a later tick of the same point keeps it for its own 1.5 s.
    val lingering = remember { mutableStateMapOf<String, Int>() }
    var tickCount by remember { mutableStateOf(0) }
    val snackbar = LocalSnackbar.current
    val appScope = LocalAppScope.current

    if (tree == null) {
        if (loaded.value) EmptyState(ChecklistsAppIcon, "Diesen Lauf gibt es nicht mehr", tint = Color.Unspecified)
        return
    }
    val run = tree.run
    val template = tree.template

    fun undoable(message: String, ticks: List<Tick>) {
        appScope?.launch {
            snackbar.currentSnackbarData?.dismiss()
            if (snackbar.showSnackbar(message, "Rückgängig", duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) vm.undo(ticks)
        }
    }

    fun set(item: Item, state: String?) {
        if (state != null && hideChecked) {
            val tick = ++tickCount
            lingering[item.id] = tick
            appScope?.launch { delay(1500); if (lingering[item.id] == tick) lingering.remove(item.id) }
        }
        vm.setState(item.id, state) {
            undoable("${item.title}: " + when (state) {
                ChecklistStates.DONE -> "erledigt"
                ChecklistStates.SKIPPED -> "nicht zutreffend"
                else -> "wieder offen"
            }, listOf(it))
        }
    }

    val groups = tree.groups.ifEmpty { listOf(Group(null, emptyList())) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = 32.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(start = 8.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                ChecklistSymbol(run.icon, 36.dp)
                Spacer(Modifier.width(12.dp))
                Text(
                    run.title, style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = "Umbenennen") { dialog = RunDialog.Rename },
                )
                Text("${tree.checked}/${tree.total}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                ToolButton(
                    if (hideChecked) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                    if (hideChecked) "Abgehakte zeigen" else "Abgehakte ausblenden",
                    { vm.setHideChecked(!hideChecked) },
                )
                var menu by remember { mutableStateOf(false) }
                Box {
                    ToolButton(Icons.Filled.MoreVert, "Mehr", { menu = true })
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("Umbenennen …") }, { menu = false; dialog = RunDialog.Rename }, leadingIcon = { Icon(Icons.Outlined.Edit, null) })
                        if (template != null) DropdownMenuItem({ Text("Vorlage öffnen") }, { menu = false; navigator.navigate(templateRoute(template.id)) },
                            leadingIcon = { Icon(Icons.AutoMirrored.Outlined.ListAlt, null) })
                        else DropdownMenuItem({ Text("Als Vorlage speichern …") }, { menu = false; dialog = RunDialog.SaveAsTemplate },
                            leadingIcon = { Icon(Icons.Outlined.SaveAs, null) })
                        DropdownMenuItem({ Text("Abschließen") }, {
                            menu = false
                            if (tree.checked < tree.total) dialog = RunDialog.Close else close(vm, run.id, run.title, navigator, appScope, snackbar)
                        }, leadingIcon = { Icon(Icons.Outlined.DoneAll, null) })
                    }
                }
            }
        }
        for (group in groups) {
            val section = group.section
            val isCollapsed = section != null && section.id in collapsed
            if (section != null) item(key = "s-" + section.id) {
                SectionHeader(
                    section, tree.icons.of(section.title),
                    onRename = { dialog = RunDialog.RenameSection(section) },
                    onUp = null, onDown = null,
                    onDelete = { if (group.items.isEmpty()) vm.deleteSection(section.id) else dialog = RunDialog.DeleteSection(section, group.items.size) },
                    modifier = Modifier.clickable(role = Role.Button, onClickLabel = if (isCollapsed) "Aufklappen" else "Zuklappen") {
                        if (isCollapsed) collapsed -= section.id else collapsed += section.id
                    },
                    leading = { Icon(if (isCollapsed) Icons.Filled.ExpandMore else Icons.Filled.ExpandLess, null, Modifier.padding(horizontal = 4.dp)) },
                    count = "${group.checked}/${group.items.size}",
                    extra = { close ->
                        if (group.checked < group.items.size) DropdownMenuItem({ Text("Alle offenen: nicht zutreffend") }, {
                            close()
                            vm.skipOpen(run.id, section.id) { undoable("${section.title}: ${it.size} nicht zutreffend", it) }
                        }, leadingIcon = { Icon(Icons.Outlined.IndeterminateCheckBox, null) })
                    },
                )
            }
            if (!isCollapsed) {
                val shown = group.items.filter { !hideChecked || !it.checked || it.id in lingering.keys }
                items(shown, key = { "i-" + it.id }) { item ->
                    RunItemRow(
                        item, tree, icon = tree.icons.of(item.title),
                        onSet = { set(item, it) },
                        onEdit = { dialog = RunDialog.EditItem(item) },
                        onAdopt = { vm.adopt(item.id) },
                        onUpdateInTemplate = { vm.updateInTemplate(item.id) },
                        onRemoveFromTemplate = { vm.removeFromTemplate(item.id) },
                        onDelete = { delete(vm, item, appScope, snackbar) },
                    )
                }
                item(key = "add-" + (section?.id ?: "loose")) {
                    AddRow(
                        "Punkt hinzufügen", { vm.addItem(Parent.run(run.id), section?.id, it, alsoInTemplate && template != null) },
                        alsoInTemplate = if (template != null) alsoInTemplate else null, onAlsoInTemplate = { alsoInTemplate = it },
                    )
                    HorizontalDivider()
                }
            }
        }
        item(key = "add-section") {
            AddRow(
                "Abschnitt hinzufügen", { vm.addSection(Parent.run(run.id), it, alsoInTemplate && template != null) }, Modifier.padding(top = 8.dp),
                alsoInTemplate = if (template != null) alsoInTemplate else null, onAlsoInTemplate = { alsoInTemplate = it },
            )
        }
    }

    when (val d = dialog) {
        null -> Unit
        RunDialog.Rename -> NameDialog("Lauf umbenennen", run.title, "Umbenennen", { vm.renameRun(run.id, it); dialog = null }, { dialog = null })
        RunDialog.SaveAsTemplate -> NameDialog("Als Vorlage speichern", run.title, "Speichern", { name ->
            dialog = null
            vm.saveAsTemplate(run.id, name) { appScope?.launch { snackbar.showSnackbar("Vorlage „$name“ gespeichert") } }
        }, { dialog = null })
        RunDialog.Close -> {
            val open = tree.total - tree.checked
            ConfirmDialog(
                "Abschließen", "${if (open == 1) "Ein Punkt ist" else "$open Punkte sind"} noch offen. Trotzdem abschließen?", "Abschließen",
                onConfirm = { dialog = null; close(vm, run.id, run.title, navigator, appScope, snackbar) },
                onDismiss = { dialog = null },
            )
        }
        is RunDialog.DeleteSection -> ConfirmDialog(
            "Abschnitt löschen", "„${d.section.title}“ mit ${points(d.count)} aus diesem Lauf löschen?", "Löschen",
            onConfirm = { vm.deleteSection(d.section.id); dialog = null }, onDismiss = { dialog = null },
        )
        is RunDialog.RenameSection -> NameDialog("Abschnitt umbenennen", d.section.title, "Umbenennen", { vm.renameSection(d.section.id, it); dialog = null }, { dialog = null })
        is RunDialog.EditItem -> ItemDialog(d.item.title, d.item.note,
            onSave = { t, n -> vm.updateItem(d.item.id, t, n); dialog = null },
            onDelete = { dialog = null; delete(vm, d.item, appScope, snackbar) },
            onDismiss = { dialog = null })
    }
}

private sealed interface RunDialog {
    data object Rename : RunDialog
    data object SaveAsTemplate : RunDialog
    data object Close : RunDialog
    data class RenameSection(val section: Section) : RunDialog
    data class DeleteSection(val section: Section, val count: Int) : RunDialog
    data class EditItem(val item: Item) : RunDialog
}

private fun close(vm: ChecklistViewModel, id: String, title: String, navigator: Navigator, scope: kotlinx.coroutines.CoroutineScope?, snackbar: androidx.compose.material3.SnackbarHostState) {
    vm.closeRun(id)
    navigator.back()
    scope?.launch { snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar("$title abgeschlossen (im Papierkorb)") }
}

private fun delete(vm: ChecklistViewModel, item: Item, scope: kotlinx.coroutines.CoroutineScope?, snackbar: androidx.compose.material3.SnackbarHostState) {
    vm.deleteItem(item.id)
    scope?.launch {
        snackbar.currentSnackbarData?.dismiss()
        if (snackbar.showSnackbar("${item.title} gelöscht", "Rückgängig", duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) vm.restoreItem(item.id)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RunItemRow(
    item: Item,
    tree: RunTree,
    icon: String?,
    onSet: (String?) -> Unit,
    onEdit: () -> Unit,
    onAdopt: () -> Unit,
    onUpdateInTemplate: () -> Unit,
    onRemoveFromTemplate: () -> Unit,
    onDelete: () -> Unit,
) {
    val state = ChecklistStates.known(item.state)
    val done = MaterialTheme.colorScheme.primary
    SwipeRow(
        onRight = { onSet(if (state == null) ChecklistStates.DONE else null) },
        onLeft = { onSet(if (state == null) ChecklistStates.SKIPPED else null) },
        rightColor = done, leftColor = MaterialTheme.colorScheme.outline,
    ) {
        Row(
            RowHeight.fillMaxWidth().combinedClickable(
                role = Role.Checkbox,
                onClickLabel = if (state == null) "Erledigt" else "Wieder offen",
                onLongClickLabel = if (state == ChecklistStates.SKIPPED) "Wieder offen" else "Nicht zutreffend",
                onClick = { onSet(if (state == null) ChecklistStates.DONE else null) },
                onLongClick = { onSet(if (state == ChecklistStates.SKIPPED) null else ChecklistStates.SKIPPED) },
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                when (state) {
                    ChecklistStates.DONE -> Icons.Filled.CheckBox
                    ChecklistStates.SKIPPED -> Icons.Filled.IndeterminateCheckBox
                    else -> Icons.Filled.CheckBoxOutlineBlank
                },
                null, Modifier.padding(12.dp),
                tint = if (state == ChecklistStates.DONE) done else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ChecklistSymbol(icon, 24.dp, Modifier.alpha(if (state != null) .5f else 1f))
            Spacer(Modifier.width(10.dp))
            ItemText(item, Modifier.weight(1f).padding(vertical = 6.dp), dim = state != null, strike = state == ChecklistStates.DONE)
            var menu by remember { mutableStateOf(false) }
            Box {
                ToolButton(Icons.Filled.MoreVert, "${item.title}: mehr", { menu = true })
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Bearbeiten …") }, { menu = false; onEdit() }, leadingIcon = { Icon(Icons.Outlined.Edit, null) })
                    if (state != ChecklistStates.SKIPPED) DropdownMenuItem({ Text("Nicht zutreffend") }, { menu = false; onSet(ChecklistStates.SKIPPED) },
                        leadingIcon = { Icon(Icons.Outlined.IndeterminateCheckBox, null) })
                    if (state != null) DropdownMenuItem({ Text("Wieder offen") }, { menu = false; onSet(null) },
                        leadingIcon = { Icon(Icons.Filled.CheckBoxOutlineBlank, null) })
                    if (tree.template != null) {
                        if (tree.counterpartOf(item) == null) DropdownMenuItem({ Text("In Vorlage übernehmen") }, { menu = false; onAdopt() },
                            leadingIcon = { Icon(Icons.Outlined.BookmarkAdd, null) })
                        else {
                            if (tree.differsFromTemplate(item)) DropdownMenuItem({ Text("In Vorlage ändern") }, { menu = false; onUpdateInTemplate() },
                                leadingIcon = { Icon(Icons.Outlined.Sync, null) })
                            DropdownMenuItem({ Text("Aus Vorlage entfernen") }, { menu = false; onRemoveFromTemplate() },
                                leadingIcon = { Icon(Icons.Outlined.BookmarkRemove, null) })
                        }
                    }
                    DropdownMenuItem({ Text("Löschen") }, { menu = false; onDelete() }, leadingIcon = { Icon(Icons.Outlined.Delete, null) })
                }
            }
        }
    }
}
