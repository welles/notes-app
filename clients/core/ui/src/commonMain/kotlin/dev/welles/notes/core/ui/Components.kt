package dev.welles.notes.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.welles.notes.core.data.NotesContext

@Composable
fun ColorDot(color: Color, size: Int = 10, modifier: Modifier = Modifier) =
    Box(modifier.size(size.dp).background(color, CircleShape))

/**
 * The one colour picker of the app: seven circles (32 visible, 48 to hit), ✓ on the selected one,
 * a radio group for screen readers. [accent] shows the strong context colours instead of the paper colours.
 */
@Composable
fun ColorRow(selected: String?, onSelect: (String) -> Unit, accent: Boolean = false, modifier: Modifier = Modifier) {
    FlowRow(modifier.selectableGroup()) {
        for (name in NoteColors.names) {
            val isSelected = name == selected
            Box(
                Modifier.size(48.dp)
                    .selectable(isSelected, role = Role.RadioButton, onClick = { onSelect(name) })
                    .semantics { contentDescription = NoteColors.label(name) },
                contentAlignment = Alignment.Center,
            ) {
                val c = if (accent) NoteColors.accent(name) else NoteColors.background(name)
                Box(
                    Modifier.size(32.dp).background(c, CircleShape)
                        .border(if (isSelected) 2.dp else 1.dp, if (isSelected) MaterialTheme.colorScheme.onSurface else Color.Black.copy(alpha = .15f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isSelected) Icon(Icons.Filled.Check, null, Modifier.size(18.dp), tint = if (accent) Color.White else NoteColors.text)
                }
            }
        }
    }
}

/** Icon button with a tooltip under the mouse (same text as for screen readers). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    size: Dp = 48.dp,
    iconSize: Dp = 24.dp,
    enabled: Boolean = true,
) {
    val button = @Composable {
        IconButton(onClick = onClick, modifier = modifier.size(size), enabled = enabled) { Icon(icon, label, Modifier.size(iconSize), tint = tint) }
    }
    if (touchFirst) button()
    else TooltipBox(TooltipDefaults.rememberPlainTooltipPositionProvider(), tooltip = { PlainTooltip { Text(label) } }, state = rememberTooltipState()) { button() }
}

/**
 * Empty state: icon 48 + noun. Inside a lazy list pass [scrollable] = false and a bounded height. A module's own app
 * icon keeps its colours with [tint] = [Color.Unspecified].
 */
@Composable
fun EmptyState(icon: ImageVector, text: String, modifier: Modifier = Modifier, scrollable: Boolean = true, tint: Color = LocalContentColor.current) {
    Column(
        modifier.fillMaxSize().then(if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier).padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, Modifier.size(48.dp).alpha(.6f), tint = tint)
        Text(text, Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Overline above a group of cards or rows. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) =
    Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)

/** Settings row: icon, title, status line, ›. */
@Composable
fun SettingsRow(icon: ImageVector, title: String, status: String?, onClick: () -> Unit, chevron: Boolean = true, statusColor: Color = Color.Unspecified) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClick = onClick, role = Role.Button).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (status != null) Text(
                status, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = statusColor.takeOrElse { MaterialTheme.colorScheme.onSurfaceVariant },
            )
        }
        if (chevron) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private inline fun Color.takeOrElse(block: () -> Color) = if (this == Color.Unspecified) block() else this

/** Forms and lists: at most 640 wide, centred. */
@Composable
fun FormColumn(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(vertical = 8.dp)) { content() }
    }
}

/** Quick capture dialog: Enter saves, Shift+Enter new line. */
@Composable
fun CaptureDialog(targetName: String, contextName: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("$targetName · $contextName") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = { Text("Schnell notieren …") },
                modifier = Modifier.fillMaxWidth().focusRequester(focus).onPreviewKeyEvent {
                    if (it.type == KeyEventType.KeyDown && it.key == Key.Enter && !it.isShiftPressed) {
                        if (text.isNotBlank()) onSave(text)
                        true
                    } else if (it.type == KeyEventType.KeyDown && it.key == Key.Escape) {
                        onDismiss(); true
                    } else false
                },
                minLines = 3,
            )
        },
        confirmButton = { TextButton(onClick = { onSave(text) }, enabled = text.isNotBlank()) { Text("Fertig") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

/** Picks a target context for "In Kontext verschieben …". */
@Composable
fun MoveToContextDialog(contexts: List<NotesContext>, exclude: String?, title: String = "In Kontext verschieben …", onPick: (String) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                for (c in contexts.filter { it.id != exclude }) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onPick(c.id) }, verticalAlignment = Alignment.CenterVertically) {
                        ColorDot(NoteColors.accent(c.color), size = 12)
                        Spacer(Modifier.width(12.dp))
                        Text(c.name, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}
