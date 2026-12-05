package dev.welles.notes.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.rememberWindowState
import dev.welles.notes.core.model.NoteColorNames
import dev.welles.notes.core.ui.ColorDot
import dev.welles.notes.core.ui.MarkdownHighlight
import dev.welles.notes.core.ui.NoteColors
import dev.welles.notes.core.ui.NotesTheme
import dev.welles.notes.core.ui.ToolButton
import kotlinx.coroutines.delay

private val WIDTH = 520.dp
private val MIN_HEIGHT = 150.dp
private val MAX_HEIGHT = 320.dp
private val LINE = 24.dp

/**
 * `notes --capture`: a small borderless post-it in the colours of the main window (accent line and chip of the
 * active context). Enter saves into the active context, Shift+Enter new line, Esc closes. It grows with the text
 * up to [MAX_HEIGHT] and shows a check mark for a moment after saving.
 * Global hotkeys are configured in the desktop environment (see README), not in the app.
 */
@Composable
fun CaptureWindow(contextName: String, contextColor: String?, onSave: (String) -> Unit, onClose: () -> Unit) {
    val state = rememberWindowState(size = DpSize(WIDTH, MIN_HEIGHT), position = WindowPosition(Alignment.Center))
    Window(onCloseRequest = onClose, title = "Stickies – Schnell notieren", state = state, undecorated = true, alwaysOnTop = true, resizable = false) {
        var text by remember { mutableStateOf("") }
        var saved by remember { mutableStateOf(false) }
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) { window.toFront(); window.requestFocus(); focus.requestFocus() }
        LaunchedEffect(saved) { if (saved) { delay(600); onClose() } }

        val lines = text.count { it == '\n' } + 1
        LaunchedEffect(lines) {
            state.size = DpSize(WIDTH, (MIN_HEIGHT + LINE * (lines - 1)).coerceAtMost(MAX_HEIGHT))
        }

        fun save() {
            if (saved) return
            if (text.isBlank()) return onClose()
            onSave(text.trim())
            saved = true
        }

        NotesTheme {
            val paper = NoteColors.background(NoteColorNames.DEFAULT)
            Column(
                Modifier.fillMaxSize().background(paper)
                    .border(1.dp, NoteColors.text.copy(alpha = .12f))
            ) {
                Box(Modifier.fillMaxWidth().height(3.dp).background(NoteColors.accent(contextColor)))
                Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    ColorDot(NoteColors.accent(contextColor))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        contextName, style = MaterialTheme.typography.labelMedium, color = NoteColors.text.copy(alpha = .7f),
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                    ToolButton(Icons.Filled.Check, "Speichern", ::save, tint = NoteColors.text, size = 32.dp, iconSize = 18.dp, enabled = !saved)
                    ToolButton(Icons.Filled.Close, "Schließen", onClose, tint = NoteColors.text, size = 32.dp, iconSize = 18.dp)
                }
                Box(Modifier.fillMaxSize().padding(start = 14.dp, end = 14.dp, bottom = 12.dp)) {
                    if (saved) {
                        Icon(Icons.Filled.Check, "Gespeichert", tint = NoteColors.text, modifier = Modifier.size(36.dp).align(Alignment.Center))
                    } else BasicTextField(
                        value = text,
                        onValueChange = { text = it },
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = NoteColors.text),
                        cursorBrush = SolidColor(NoteColors.text),
                        visualTransformation = MarkdownHighlight,
                        modifier = Modifier.fillMaxSize().padding(top = 4.dp).verticalScroll(rememberScrollState())
                            .focusRequester(focus).onPreviewKeyEvent {
                                if (it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                when {
                                    it.key == Key.Escape -> { onClose(); true }
                                    (it.key == Key.Enter || it.key == Key.NumPadEnter) && !it.isShiftPressed -> { save(); true }
                                    else -> false
                                }
                            },
                        decorationBox = { inner ->
                            Box {
                                if (text.isEmpty()) Text("Notiz …", style = MaterialTheme.typography.bodyLarge, color = NoteColors.text.copy(alpha = .55f))
                                inner()
                            }
                        },
                    )
                }
            }
        }
    }
}
