package dev.welles.notes.feature.ideas.ui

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

/** Longest name of a task made from an idea (as the server). */
const val MAX_TASK_TITLE = 200

/** "Daraus Aufgabe machen": the task's title, the idea's at first (all selected, to be typed over). */
@Composable
fun IdeaTaskDialog(initial: String, onCreate: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(TextFieldValue(initial.take(MAX_TASK_TITLE), TextRange(0, initial.take(MAX_TASK_TITLE).length))) }
    val focus = remember { FocusRequester() }
    fun create() { if (name.text.isNotBlank()) onCreate(name.text.trim()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Daraus Aufgabe machen") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.copy(text = it.text.replace('\n', ' ').take(MAX_TASK_TITLE)) },
                label = { Text("Aufgabe") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { create() }),
                modifier = Modifier.focusRequester(focus),
            )
        },
        confirmButton = { TextButton(onClick = ::create, enabled = name.text.isNotBlank()) { Text("Anlegen") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}
