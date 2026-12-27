package dev.welles.notes.feature.stickies.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.CenterFocusStrong
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PictureInPictureAlt
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.welles.notes.core.model.NoteColorNames
import dev.welles.notes.core.ui.ColorRow
import dev.welles.notes.core.ui.LocalAppScope
import dev.welles.notes.core.ui.LocalSnackbar
import dev.welles.notes.core.ui.MarkdownHighlight
import dev.welles.notes.core.ui.MoveToContextDialog
import dev.welles.notes.core.ui.NoteColors
import dev.welles.notes.core.ui.ToolButton
import dev.welles.notes.core.ui.ImageButton
import dev.welles.notes.core.ui.ImageThumbnails
import dev.welles.notes.core.ui.LinkPreviewRow
import dev.welles.notes.core.ui.pasteImages
import dev.welles.notes.core.ui.rememberImageInsertion
import dev.welles.notes.core.ui.collectAsStateCompat
import dev.welles.notes.feature.stickies.StickyDesktopPlacement
import kotlinx.coroutines.launch
import org.koin.compose.getKoin
import org.koin.compose.viewmodel.koinViewModel

/**
 * Creating and editing look the same: a large sticky floating over the board, so a new one already looks
 * like the sticky it becomes. Closing in any way (✓, back, Esc, tap next to it, Strg+Enter) saves;
 * ⋮ › "Änderungen verwerfen" leaves it as it was. [id] null creates a new sticky (only if something was entered).
 */
@Composable
fun StickyEditorDialog(id: String?, onClose: () -> Unit, initialText: String = "") {
    val vm: StickyEditorViewModel = koinViewModel()
    val contexts by vm.contextList.collectAsStateCompat()
    val snackbar = LocalSnackbar.current
    // Snackbars outlive the editor (it closes before "Rückgängig" can be tapped).
    val scope = LocalAppScope.current ?: rememberCoroutineScope()
    val desktop: StickyDesktopPlacement? = getKoin().getOrNull()
    val onDesktop by (desktop?.onDesktop ?: noneOnDesktop).collectAsStateCompat()
    var loaded by remember { mutableStateOf(id == null) }
    var field by remember { mutableStateOf(TextFieldValue(if (id == null) initialText else "", TextRange(if (id == null) initialText.length else 0))) }
    val text = field.text
    var color by remember { mutableStateOf(NoteColorNames.DEFAULT) }
    var pinned by remember { mutableStateOf(false) }
    var contextId by remember { mutableStateOf<String?>(null) }
    // Deleted, moved or discarded: nothing more to save on closing.
    var finished by remember { mutableStateOf(false) }
    var colors by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }

    LaunchedEffect(id) {
        if (id != null) vm.load(id)?.let { s ->
            field = TextFieldValue(s.text, TextRange(s.text.length)); color = s.color; pinned = s.pinned; contextId = s.contextId
        }
        loaded = true
        runCatching { focus.requestFocus() }
    }

    // Reads the states themselves at dispose time: a handler that sets `finished` and closes in the same event
    // removes the dialog before it recomposes, so a remembered snapshot would still say "not finished".
    DisposableEffect(id) {
        onDispose { if (loaded && !finished) vm.save(id, field.text, color, pinned) }
    }
    val images = rememberImageInsertion(field, { field = it }) {
        scope.launch { snackbar.showSnackbar("Bild konnte nicht eingefügt werden", duration = SnackbarDuration.Short) }
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        // Tapping next to the sticky closes it (and saves).
        Box(
            Modifier.fillMaxSize().clickable(MutableInteractionSource(), indication = null, onClick = onClose)
                .safeDrawingPadding().imePadding().padding(20.dp)
                .onPreviewKeyEvent {
                    if (it.type == KeyEventType.KeyDown && it.key == Key.Enter && it.isCtrlPressed) { onClose(); true } else false
                },
            contentAlignment = Alignment.Center,
        ) {
            StickyPaper(
                color = color,
                fold = 30.dp,
                elevation = 16.dp,
                modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth().heightIn(min = 300.dp)
                    // Taps on the paper itself must not close it.
                    .clickable(MutableInteractionSource(), indication = null) { runCatching { focus.requestFocus() } },
            ) {
                Column(Modifier.padding(start = 20.dp, top = 18.dp, end = 8.dp, bottom = 4.dp)) {
                    BasicTextField(
                        value = field,
                        onValueChange = { field = it },
                        textStyle = MaterialTheme.typography.bodyLarge.inStickyFont().copy(color = NoteColors.text),
                        cursorBrush = SolidColor(NoteColors.text),
                        visualTransformation = MarkdownHighlight,
                        minLines = 8,
                        // weight(fill = false): with the keyboard open the toolbar below stays visible.
                        modifier = Modifier.weight(1f, fill = false).fillMaxWidth().padding(end = 12.dp).heightIn(max = 520.dp)
                            .verticalScroll(rememberScrollState()).focusRequester(focus).pasteImages(images.paste),
                        decorationBox = { inner ->
                            Box {
                                if (text.isEmpty()) Text("Notiz …", style = MaterialTheme.typography.bodyLarge, color = NoteColors.text.copy(alpha = .55f))
                                inner()
                            }
                        },
                    )
                    ImageThumbnails(text, onClick = { image -> field = field.copy(selection = TextRange(image.end)); runCatching { focus.requestFocus() } },
                        modifier = Modifier.padding(top = 8.dp, end = 12.dp))
                    LinkPreviewRow(text, Modifier.padding(top = 8.dp, end = 12.dp))
                    // [Farbe] [Bild] [Pin] [Löschen] [⋮] … [✓] along the bottom edge, leaving the folded corner free.
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp, end = 22.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box {
                            ToolButton(Icons.Outlined.Palette, "Farbe", { colors = true }, tint = NoteColors.text)
                            DropdownMenu(colors, { colors = false }) {
                                ColorRow(color, { color = it; colors = false }, modifier = Modifier.padding(horizontal = 8.dp).widthIn(max = 48.dp * 7))
                            }
                        }
                        ImageButton(images.picker, NoteColors.text)
                        ToolButton(if (pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin, if (pinned) "Lösen" else "Anpinnen", { pinned = !pinned }, tint = NoteColors.text)
                        if (id != null) ToolButton(Icons.Outlined.Delete, "Löschen", {
                            finished = true
                            vm.delete(id)
                            onClose()
                            scope.launch {
                                snackbar.currentSnackbarData?.dismiss()
                                if (snackbar.showSnackbar("Sticky gelöscht", "Rückgängig", duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) vm.restore(id)
                            }
                        }, tint = NoteColors.text)
                        Box {
                            ToolButton(Icons.Filled.MoreVert, "Mehr", { menu = true }, tint = NoteColors.text)
                            DropdownMenu(menu, { menu = false }) {
                                if (id != null && contexts.size > 1) DropdownMenuItem(
                                    text = { Text("In Kontext verschieben …") }, leadingIcon = { Icon(Icons.Outlined.DriveFileMove, null) },
                                    onClick = { menu = false; moving = true },
                                )
                                if (id != null && desktop != null) DropdownMenuItem(
                                    text = { Text(if (id in onDesktop) "Auf dem Desktop zeigen" else "Auf den Desktop legen") },
                                    leadingIcon = { Icon(Icons.Outlined.PictureInPictureAlt, null) },
                                    onClick = { menu = false; onClose(); desktop.place(id) },
                                )
                                if (id != null && desktop != null && id in onDesktop) DropdownMenuItem(
                                    text = { Text("Auf diesen Bildschirm holen") }, leadingIcon = { Icon(Icons.Outlined.CenterFocusStrong, null) },
                                    onClick = { menu = false; onClose(); desktop.rescue(id) },
                                )
                                DropdownMenuItem(
                                    text = { Text("Änderungen verwerfen") }, leadingIcon = { Icon(Icons.AutoMirrored.Outlined.Undo, null) },
                                    onClick = { menu = false; finished = true; onClose() },
                                )
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        ToolButton(Icons.Filled.Check, "Fertig", onClose, tint = NoteColors.text)
                    }
                }
            }
        }
    }

    if (moving && id != null) {
        MoveToContextDialog(contexts, exclude = contextId, onPick = { target ->
            val from = contextId
            moving = false
            finished = true
            vm.saveAndMove(id, text, color, pinned, target)
            onClose()
            scope.launch {
                snackbar.currentSnackbarData?.dismiss()
                val r = snackbar.showSnackbar("Sticky verschoben", "Rückgängig", duration = SnackbarDuration.Short)
                if (r == SnackbarResult.ActionPerformed && from != null) vm.moveTo(id, from)
            }
        }, onDismiss = { moving = false })
    }
}

