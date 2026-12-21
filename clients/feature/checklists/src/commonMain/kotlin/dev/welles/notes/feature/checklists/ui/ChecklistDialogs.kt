package dev.welles.notes.feature.checklists.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import dev.welles.notes.feature.checklists.data.MAX_NOTE
import dev.welles.notes.feature.checklists.data.MAX_TITLE

/** Asks for a name (a new template, a run to start, a template to save, a section); [onDone] gets it trimmed. */
@Composable
fun NameDialog(heading: String, initial: String, action: String, onDone: (String) -> Unit, onDismiss: () -> Unit) {
    var value by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    val focus = remember { FocusRequester() }
    val ok = value.text.isNotBlank()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(heading) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { if (it.text.length <= MAX_TITLE) value = it },
                label = { Text("Name") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (ok) onDone(value.text.trim()) }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        confirmButton = { TextButton(onClick = { onDone(value.text.trim()) }, enabled = ok) { Text(action) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
    LaunchedEffect(Unit) { focus.requestFocus() }
}

/** Title and note of a point; "Löschen" too. */
@Composable
fun ItemDialog(title: String, note: String?, onSave: (String, String?) -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit) {
    var t by remember { mutableStateOf(title) }
    var n by remember { mutableStateOf(note ?: "") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Punkt") },
        text = {
            Column {
                OutlinedTextField(
                    value = t, onValueChange = { if (it.length <= MAX_TITLE) t = it.replace('\n', ' ') }, label = { Text("Punkt") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = n, onValueChange = { if (it.length <= MAX_NOTE) n = it }, label = { Text("Notiz") }, minLines = 3, maxLines = 8,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSave(t.trim(), n.takeIf { it.isNotBlank() }) }, enabled = t.isNotBlank()) { Text("Speichern") } },
        dismissButton = {
            TextButton(onClick = onDelete) { Text("Löschen") }
            TextButton(onClick = onDismiss) { Text("Abbrechen") }
        },
    )
}

/** A yes/no question before something that is hard to undo. */
@Composable
fun ConfirmDialog(heading: String, text: String, action: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(heading) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(action) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}
