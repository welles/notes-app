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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.welles.notes.core.ui.EmptyState
import dev.welles.notes.core.ui.LocalAppScope
import dev.welles.notes.core.ui.LocalSnackbar
import dev.welles.notes.core.ui.MoveToContextDialog
import dev.welles.notes.core.ui.Navigator
import dev.welles.notes.core.ui.ToolButton
import dev.welles.notes.core.ui.collectAsStateCompat
import dev.welles.notes.feature.checklists.ChecklistsAppIcon
import dev.welles.notes.feature.checklists.data.Group
import dev.welles.notes.feature.checklists.data.Item
import dev.welles.notes.feature.checklists.data.Parent
import dev.welles.notes.feature.checklists.data.Section
import dev.welles.notes.feature.checklists.data.TemplateTree
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import org.koin.compose.viewmodel.koinViewModel

/** One template: name, sections and points, edited in place; "Lauf starten" makes a copy to tick off. */
@Composable
fun TemplateScreen(id: String, navigator: Navigator) {
    val vm: ChecklistViewModel = koinViewModel()
    val flow: Flow<TemplateTree?> = remember(id) { vm.template(id) }
    val loaded = remember(id) { mutableStateOf(false) }
    val treeState = flowState(flow) { loaded.value = true }
    val tree = treeState
    val contexts by vm.contextList.collectAsStateCompat()
    var dialog by remember { mutableStateOf<TemplateDialog?>(null) }
    val snackbar = LocalSnackbar.current
    val appScope = LocalAppScope.current

    if (tree == null) {
        if (loaded.value) EmptyState(ChecklistsAppIcon, "Diese Vorlage gibt es nicht mehr", tint = Color.Unspecified)
        return
    }
    val template = tree.template
    val groups = tree.groups.ifEmpty { listOf(Group(null, emptyList())) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 8.dp, bottom = 32.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                ChecklistSymbol(template.icon, 36.dp)
                Spacer(Modifier.width(12.dp))
                Text(
                    template.title, style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = "Umbenennen") { dialog = TemplateDialog.Rename },
                )
                var menu by remember { mutableStateOf(false) }
                Box {
                    ToolButton(Icons.Filled.MoreVert, "Mehr", { menu = true })
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("Umbenennen …") }, { menu = false; dialog = TemplateDialog.Rename }, leadingIcon = { Icon(Icons.Outlined.Edit, null) })
                        DropdownMenuItem({ Text("In der Liste nach oben") }, { menu = false; vm.moveTemplateBy(id, -1) }, leadingIcon = { Icon(Icons.Outlined.ArrowUpward, null) })
                        DropdownMenuItem({ Text("In der Liste nach unten") }, { menu = false; vm.moveTemplateBy(id, 1) }, leadingIcon = { Icon(Icons.Outlined.ArrowDownward, null) })
                        if (contexts.size > 1) DropdownMenuItem({ Text("In Kontext verschieben …") }, { menu = false; dialog = TemplateDialog.Move }, leadingIcon = { Icon(Icons.Outlined.DriveFileMove, null) })
                        DropdownMenuItem({ Text("Löschen") }, {
                            menu = false
                            vm.deleteTemplate(id)
                            navigator.back()
                            appScope?.launch { snackbar.showSnackbar("${template.title} gelöscht (im Papierkorb)") }
                        }, leadingIcon = { Icon(Icons.Outlined.Delete, null) })
                    }
                }
            }
        }
        item {
            Button(onClick = { dialog = TemplateDialog.Start }, modifier = Modifier.padding(vertical = 8.dp)) {
                Icon(Icons.Filled.PlayArrow, null)
                Spacer(Modifier.width(6.dp))
                Text("Lauf starten")
            }
        }
        for (group in groups) {
            val section = group.section
            if (section != null) item(key = "s-" + section.id) {
                SectionHeader(
                    section, tree.icons.of(section.title),
                    onRename = { dialog = TemplateDialog.RenameSection(section) },
                    onUp = { vm.moveSectionBy(section.id, -1) },
                    onDown = { vm.moveSectionBy(section.id, 1) },
                    onDelete = { if (group.items.isEmpty()) vm.deleteSection(section.id) else dialog = TemplateDialog.DeleteSection(section, group.items.size) },
                )
            }
            items(group.items, key = { "i-" + it.id }) { item ->
                Row(
                    RowHeight.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Bearbeiten") { dialog = TemplateDialog.EditItem(item) }.padding(start = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ChecklistSymbol(tree.icons.of(item.title), 24.dp)
                    Spacer(Modifier.width(12.dp))
                    ItemText(item, Modifier.weight(1f).padding(vertical = 6.dp))
                }
            }
            item(key = "add-" + (section?.id ?: "loose")) {
                AddRow("Punkt hinzufügen", { vm.addItem(Parent.template(id), section?.id, it, alsoInTemplate = false) })
                HorizontalDivider()
            }
        }
        item(key = "add-section") { AddRow("Abschnitt hinzufügen", { vm.addSection(Parent.template(id), it, alsoInTemplate = false) }, Modifier.padding(top = 8.dp)) }
    }

    when (val d = dialog) {
        null -> Unit
        TemplateDialog.Rename -> NameDialog("Vorlage umbenennen", template.title, "Umbenennen", { vm.renameTemplate(id, it); dialog = null }, { dialog = null })
        TemplateDialog.Start -> NameDialog("Lauf starten", template.title, "Starten", { name ->
            dialog = null
            vm.startRun(id, name) { run ->
                if (run != null) navigator.navigate(runRoute(run))
                else appScope?.launch { snackbar.showSnackbar("Diese Vorlage gibt es nicht mehr") }
            }
        }, { dialog = null })
        TemplateDialog.Move -> MoveToContextDialog(contexts, template.contextId, onPick = { vm.moveTemplate(id, it); dialog = null; navigator.back() }, onDismiss = { dialog = null })
        is TemplateDialog.DeleteSection -> ConfirmDialog(
            "Abschnitt löschen", "„${d.section.title}“ mit ${points(d.count)} löschen?", "Löschen",
            onConfirm = { vm.deleteSection(d.section.id); dialog = null }, onDismiss = { dialog = null },
        )
        is TemplateDialog.RenameSection -> NameDialog("Abschnitt umbenennen", d.section.title, "Umbenennen", { vm.renameSection(d.section.id, it); dialog = null }, { dialog = null })
        is TemplateDialog.EditItem -> ItemDialog(d.item.title, d.item.note,
            onSave = { t, n -> vm.updateItem(d.item.id, t, n); dialog = null },
            onDelete = {
                dialog = null
                vm.deleteItem(d.item.id)
                appScope?.launch {
                    snackbar.currentSnackbarData?.dismiss()
                    if (snackbar.showSnackbar("${d.item.title} gelöscht", "Rückgängig", duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) vm.restoreItem(d.item.id)
                }
            },
            onDismiss = { dialog = null })
    }
}

private sealed interface TemplateDialog {
    data object Rename : TemplateDialog
    data object Start : TemplateDialog
    data object Move : TemplateDialog
    data class RenameSection(val section: Section) : TemplateDialog
    data class DeleteSection(val section: Section, val count: Int) : TemplateDialog
    data class EditItem(val item: Item) : TemplateDialog
}

/** "einem Punkt", "3 Punkten". */
fun points(count: Int) = if (count == 1) "einem Punkt" else "$count Punkten"

/** Title and note of a point. */
@Composable
fun ItemText(item: Item, modifier: Modifier = Modifier, dim: Boolean = false, strike: Boolean = false) {
    Column(modifier, verticalArrangement = Arrangement.Center) {
        Text(
            item.title,
            color = if (dim) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            textDecoration = if (strike) androidx.compose.ui.text.style.TextDecoration.LineThrough else null,
        )
        item.note?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3)
        }
    }
}

/** A section's title with its menu (also used in a run, with [extra] items and a count). */
@Composable
fun SectionHeader(
    section: Section,
    icon: String?,
    onRename: () -> Unit,
    onUp: (() -> Unit)?,
    onDown: (() -> Unit)?,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    leading: @Composable () -> Unit = {},
    count: String? = null,
    extra: @Composable (close: () -> Unit) -> Unit = {},
) {
    Row(modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        leading()
        ChecklistSymbol(icon, 22.dp)
        Spacer(Modifier.width(8.dp))
        Text(section.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        count?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        var menu by remember { mutableStateOf(false) }
        Box {
            ToolButton(Icons.Filled.MoreVert, "${section.title}: mehr", { menu = true })
            DropdownMenu(menu, { menu = false }) {
                extra { menu = false }
                DropdownMenuItem({ Text("Umbenennen …") }, { menu = false; onRename() }, leadingIcon = { Icon(Icons.Outlined.Edit, null) })
                onUp?.let { DropdownMenuItem({ Text("Nach oben") }, { menu = false; it() }, leadingIcon = { Icon(Icons.Outlined.ArrowUpward, null) }) }
                onDown?.let { DropdownMenuItem({ Text("Nach unten") }, { menu = false; it() }, leadingIcon = { Icon(Icons.Outlined.ArrowDownward, null) }) }
                DropdownMenuItem({ Text("Abschnitt löschen") }, { menu = false; onDelete() }, leadingIcon = { Icon(Icons.Outlined.Delete, null) })
            }
        }
    }
}

/** The current value of [flow] (null until the first), calling [onFirst] once the first value arrived. */
@Composable
fun <T> flowState(flow: Flow<T?>, onFirst: () -> Unit): T? {
    var value by remember(flow) { mutableStateOf<T?>(null) }
    androidx.compose.runtime.LaunchedEffect(flow) {
        flow.collect {
            value = it
            onFirst()
        }
    }
    return value
}
