package dev.welles.notes.feature.ideas.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Air
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.welles.notes.core.ui.ImageButton
import dev.welles.notes.core.ui.ImageThumbnails
import dev.welles.notes.core.ui.LocalAppScope
import dev.welles.notes.core.ui.LocalSnackbar
import dev.welles.notes.core.ui.MarkdownHighlight
import dev.welles.notes.core.ui.MoveToContextDialog
import dev.welles.notes.core.ui.ToolButton
import dev.welles.notes.core.ui.collectAsStateCompat
import dev.welles.notes.core.ui.pasteImages
import dev.welles.notes.core.ui.rememberImageInsertion
import dev.welles.notes.feature.ideas.data.IdeaStates
import dev.welles.notes.feature.ideas.data.IdeaText
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koin.compose.viewmodel.koinViewModel

/**
 * One idea over the whole screen: title and text, saved on their own (shortly after typing stops and on leaving).
 * Every save is part of the history, so there is nothing to confirm. [id] null starts a new idea (created once
 * something is written). Changes from elsewhere show right away unless something is typed here.
 */
@Composable
fun IdeaEditorDialog(id: String?, onClose: () -> Unit, initialText: String = "") {
    val vm: IdeaEditorViewModel = koinViewModel()
    val contexts by vm.contextList.collectAsStateCompat()
    val snackbar = LocalSnackbar.current
    // Snackbars outlive the editor (it closes before "Rückgängig" can be tapped).
    val scope = LocalAppScope.current ?: rememberCoroutineScope()
    var ideaId by remember { mutableStateOf(id) }
    var loaded by remember { mutableStateOf(id == null) }
    var title by remember { mutableStateOf("") }
    var field by remember { mutableStateOf(TextFieldValue(initialText, TextRange(initialText.length))) }
    var icon by remember { mutableStateOf<String?>(null) }
    var state by remember { mutableStateOf<String?>(null) }
    var contextId by remember { mutableStateOf<String?>(null) }
    // What is stored: typing is anything that differs from it.
    var saved by remember { mutableStateOf(if (id == null) "" to "" else null) }
    // Deleted, archived or moved: nothing more to save on closing.
    var finished by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(false) }
    val saving = remember { Mutex() }
    val focus = remember { FocusRequester() }
    val current by rememberUpdatedState(title.trim() to field.text)

    suspend fun save() = saving.withLock {
        val now = current
        if (finished || !loaded || now == saved) return@withLock
        vm.save(ideaId, now.first, now.second)?.let { ideaId = it }
        saved = now
    }

    LaunchedEffect(id) {
        if (id != null) vm.load(id)?.let { idea ->
            title = idea.title ?: ""
            field = TextFieldValue(idea.content, TextRange(idea.content.length))
            saved = title to idea.content
            icon = idea.icon; state = idea.state; contextId = idea.contextId
        }
        loaded = true
        if (id == null || field.text.isEmpty()) runCatching { focus.requestFocus() }
    }

    // Shortly after typing stops.
    LaunchedEffect(current, loaded) {
        if (!loaded || current == saved) return@LaunchedEffect
        delay(800)
        save()
    }

    // Changes from elsewhere (sync, the server's icon): shown unless something is typed here.
    LaunchedEffect(ideaId) {
        val shown = ideaId ?: return@LaunchedEffect
        vm.observe(shown).collect { idea ->
            if (idea == null) return@collect
            icon = idea.icon; state = idea.state; contextId = idea.contextId
            saving.withLock {
                val remote = (idea.title ?: "") to idea.content
                if (current == saved && remote != saved) {
                    title = remote.first
                    field = TextFieldValue(remote.second, TextRange(minOf(field.selection.end, remote.second.length)))
                    saved = remote
                }
            }
        }
    }

    // Leaving in any way saves (in the view model's scope: the dialog is gone by then).
    DisposableEffect(Unit) {
        onDispose { if (loaded && !finished && current != saved) vm.saveLater(ideaId, current.first, current.second) }
    }

    val images = rememberImageInsertion(field, { field = it }) {
        scope.launch { snackbar.showSnackbar("Bild konnte nicht eingefügt werden", duration = SnackbarDuration.Short) }
    }

    fun archive(newState: String) {
        val shown = ideaId ?: return onClose()
        scope.launch {
            save()
            finished = true
            vm.setState(shown, newState)
            onClose()
            snackbar.currentSnackbarData?.dismiss()
            val label = if (newState == IdeaStates.IMPLEMENTED) "Umgesetzt · im Archiv" else "Losgelassen · im Archiv"
            if (snackbar.showSnackbar(label, "Rückgängig", duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) vm.setState(shown, null)
        }
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().imePadding().fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    ToolButton(Icons.AutoMirrored.Filled.ArrowBack, "Zurück", onClose)
                    if (icon != null) IdeaSymbol(icon, 28.dp, Modifier.padding(end = 8.dp))
                    val placeholder = IdeaText.firstLine(field.text).ifEmpty { "Titel" }
                    BasicTextField(
                        value = title,
                        onValueChange = { title = it.replace('\n', ' ').take(500) },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.titleLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        modifier = Modifier.weight(1f).padding(end = 12.dp),
                        decorationBox = { inner ->
                            Box {
                                if (title.isEmpty()) Text(placeholder, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                inner()
                            }
                        },
                    )
                }
                IdeaStates.label(state)?.let { label ->
                    Row(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        TextButton(onClick = { ideaId?.let { vm.setState(it, null) } }) {
                            Icon(Icons.Outlined.Unarchive, null, Modifier.padding(end = 6.dp))
                            Text("Wieder aufnehmen")
                        }
                    }
                }
                BasicTextField(
                    value = field,
                    onValueChange = { field = it },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    visualTransformation = MarkdownHighlight,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth().weight(1f).padding(horizontal = 16.dp, vertical = 8.dp)
                        .verticalScroll(rememberScrollState()).focusRequester(focus).pasteImages(images.paste),
                    decorationBox = { inner ->
                        Box {
                            if (field.text.isEmpty()) Text("Idee …", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            inner()
                        }
                    },
                )
                ImageThumbnails(field.text, onClick = { image -> field = field.copy(selection = TextRange(image.end)); runCatching { focus.requestFocus() } },
                    modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 16.dp))
                Row(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    ImageButton(images.picker)
                    if (ideaId != null) ToolButton(Icons.Outlined.History, "Verlauf", { scope.launch { save(); history = true } })
                    Spacer(Modifier.weight(1f))
                    if (ideaId != null && !IdeaStates.archived(state)) {
                        TextButton(onClick = { archive(IdeaStates.IMPLEMENTED) }) {
                            Icon(Icons.Outlined.TaskAlt, null, Modifier.padding(end = 6.dp)); Text("Umgesetzt")
                        }
                        TextButton(onClick = { archive(IdeaStates.RELEASED) }) {
                            Icon(Icons.Outlined.Air, null, Modifier.padding(end = 6.dp)); Text("Loslassen")
                        }
                    }
                    if (ideaId != null) Box {
                        ToolButton(Icons.Filled.MoreVert, "Mehr", { menu = true })
                        DropdownMenu(menu, { menu = false }) {
                            if (contexts.size > 1) DropdownMenuItem(
                                text = { Text("In Kontext verschieben …") }, leadingIcon = { Icon(Icons.AutoMirrored.Outlined.DriveFileMove, null) },
                                onClick = { menu = false; moving = true },
                            )
                            DropdownMenuItem(
                                text = { Text("Löschen") }, leadingIcon = { Icon(Icons.Outlined.Delete, null) },
                                onClick = {
                                    menu = false
                                    val shown = ideaId ?: return@DropdownMenuItem
                                    scope.launch {
                                        save()
                                        finished = true
                                        vm.delete(shown)
                                        onClose()
                                        snackbar.currentSnackbarData?.dismiss()
                                        if (snackbar.showSnackbar("Idee gelöscht", "Rückgängig", duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) vm.restore(shown)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    val shown = ideaId
    if (moving && shown != null) {
        MoveToContextDialog(contexts, exclude = contextId, onPick = { target ->
            val from = contextId
            moving = false
            scope.launch {
                save()
                finished = true
                vm.moveTo(shown, target)
                onClose()
                snackbar.currentSnackbarData?.dismiss()
                val r = snackbar.showSnackbar("Idee verschoben", "Rückgängig", duration = SnackbarDuration.Short)
                if (r == SnackbarResult.ActionPerformed && from != null) vm.moveTo(shown, from)
            }
        }, onDismiss = { moving = false })
    }

    if (history && shown != null) IdeaHistoryDialog(
        shown, vm,
        onRestored = { history = false; scope.launch { snackbar.showSnackbar("Fassung wiederhergestellt", duration = SnackbarDuration.Short) } },
        onFailed = { scope.launch { snackbar.showSnackbar("Verlauf nur online", duration = SnackbarDuration.Short) } },
        onClose = { history = false },
    )
}
