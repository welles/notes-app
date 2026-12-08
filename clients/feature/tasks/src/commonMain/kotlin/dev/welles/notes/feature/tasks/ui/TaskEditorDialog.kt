package dev.welles.notes.feature.tasks.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.welles.notes.core.ui.ColorDot
import dev.welles.notes.core.ui.LocalAppScope
import dev.welles.notes.core.ui.LocalSnackbar
import dev.welles.notes.core.ui.MarkdownHighlight
import dev.welles.notes.core.ui.MoveToContextDialog
import dev.welles.notes.core.ui.SectionLabel
import dev.welles.notes.core.ui.ToolButton
import dev.welles.notes.core.ui.collectAsStateCompat
import dev.welles.notes.core.ui.ImageButton
import dev.welles.notes.core.ui.ImageThumbnails
import dev.welles.notes.core.ui.MarkdownContent
import dev.welles.notes.core.ui.pasteImages
import dev.welles.notes.core.ui.rememberImageInsertion
import dev.welles.notes.feature.tasks.data.TaskEdit
import kotlinx.coroutines.flow.flowOf
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel

/** Priority chips: P1–P3 and none. */
private val PRIORITY_CHOICES = listOf(1, 2, 3, null)

/**
 * Creating and editing a task: title, priority, description (Markdown, edit or preview). Closing in any way (Fertig,
 * back, tap next to it) saves; [id] null creates a new task in the active context (only with a title).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TaskEditorDialog(id: String?, onClose: () -> Unit, initialTitle: String = "") {
    val vm: TaskEditorViewModel = koinViewModel()
    val contexts by vm.contextList.collectAsStateCompat()
    val live by remember(id) { id?.let(vm::observe) ?: flowOf(null) }.collectAsState(null)
    val snackbar = LocalSnackbar.current
    // Snackbars outlive the editor (it closes before "Rückgängig" can be tapped).
    val scope = LocalAppScope.current ?: rememberCoroutineScope()
    var loaded by remember { mutableStateOf(id == null) }
    var title by remember { mutableStateOf(if (id == null) initialTitle.trim() else "") }
    var priority by remember { mutableStateOf<Int?>(null) }
    var descriptionField by remember { mutableStateOf(TextFieldValue("")) }
    val description = descriptionField.text
    var preview by remember { mutableStateOf(false) }
    var contextId by remember { mutableStateOf<String?>(null) }
    // Deleted or moved: nothing more to save on closing.
    var finished by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }

    LaunchedEffect(id) {
        if (id != null) vm.load(id)?.let { t ->
            title = t.title; priority = t.priority; descriptionField = t.description.orEmpty().let { TextFieldValue(it, TextRange(it.length)) }; contextId = t.contextId
            preview = !t.description.isNullOrBlank()
        }
        loaded = true
        if (id == null) runCatching { focus.requestFocus() }
    }

    fun edit() = TaskEdit(title, descriptionField.text, priority)
    val images = rememberImageInsertion(descriptionField, { descriptionField = it }) {
        scope.launch { snackbar.showSnackbar("Bild konnte nicht eingefügt werden", duration = SnackbarDuration.Short) }
    }

    // Reads the states at dispose time: a handler that sets `finished` and closes in the same event removes the
    // dialog before it recomposes.
    DisposableEffect(id) {
        onDispose { if (loaded && !finished) vm.save(id, edit()) }
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            tonalElevation = 6.dp,
            modifier = Modifier.padding(16.dp).imePadding().widthIn(max = 560.dp).fillMaxWidth(),
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    live?.icon?.let { TaskSymbol(it, 32.dp) }
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it.replace('\n', ' ') },
                        label = { Text("Titel") },
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        modifier = Modifier.weight(1f).focusRequester(focus),
                    )
                }
                SectionLabel("Priorität")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (p in PRIORITY_CHOICES) FilterChip(
                        selected = priority == p,
                        onClick = { priority = p },
                        label = { Text(if (p == null) "Keine" else "P$p") },
                        leadingIcon = { ColorDot(PriorityColors.of(p), size = 10) },
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel("Beschreibung", Modifier.weight(1f))
                    if (preview) ToolButton(Icons.Outlined.Edit, "Bearbeiten", { preview = false })
                    else {
                        ImageButton(images.picker)
                        ToolButton(Icons.Outlined.Visibility, "Vorschau", { preview = true }, enabled = description.isNotBlank())
                    }
                }
                if (preview) MarkdownContent(
                    description,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { preview = false },
                )
                else OutlinedTextField(
                    value = descriptionField,
                    onValueChange = { descriptionField = it },
                    visualTransformation = MarkdownHighlight,
                    minLines = 4,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp).pasteImages(images.paste),
                )
                if (!preview) ImageThumbnails(description, onClick = { image -> descriptionField = descriptionField.copy(selection = TextRange(image.end)) })
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (id != null) {
                        ToolButton(Icons.Outlined.Brush, "Icon neu zeichnen", { vm.redrawIcon(id) }, enabled = live?.icon != null)
                        if (contexts.size > 1) ToolButton(Icons.Outlined.DriveFileMove, "In Kontext verschieben", { moving = true })
                        ToolButton(Icons.Outlined.Delete, "Löschen", {
                            finished = true
                            vm.delete(id)
                            onClose()
                            scope.launch {
                                snackbar.currentSnackbarData?.dismiss()
                                val r = snackbar.showSnackbar("Aufgabe gelöscht", "Rückgängig", duration = SnackbarDuration.Short)
                                if (r == SnackbarResult.ActionPerformed) vm.restore(id)
                            }
                        })
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onClose) { Text("Fertig") }
                }
            }
        }
    }

    if (moving && id != null) {
        MoveToContextDialog(contexts, exclude = contextId, onPick = { target ->
            val from = contextId
            moving = false
            finished = true
            vm.saveAndMove(id, edit(), target)
            onClose()
            scope.launch {
                snackbar.currentSnackbarData?.dismiss()
                val r = snackbar.showSnackbar("Aufgabe verschoben", "Rückgängig", duration = SnackbarDuration.Short)
                if (r == SnackbarResult.ActionPerformed && from != null) vm.moveTo(id, from)
            }
        }, onDismiss = { moving = false })
    }
}
