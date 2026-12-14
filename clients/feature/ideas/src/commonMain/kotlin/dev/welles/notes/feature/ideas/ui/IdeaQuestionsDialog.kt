package dev.welles.notes.feature.ideas.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import dev.welles.notes.core.ui.ToolButton

/** Claude's questions about an idea, each with a field for the answer (typed or said). [onAnswer]: question to answer. */
@Composable
fun IdeaQuestionsDialog(questions: List<String>, onAnswer: (List<Pair<String, String>>) -> Unit, onDismiss: () -> Unit) {
    val answers = remember(questions) { mutableStateListOf(*Array(questions.size) { "" }) }
    // The field a spoken answer goes to.
    var target by remember { mutableStateOf(0) }
    val dictate = rememberDictation { spoken ->
        answers[target] = if (answers[target].isBlank()) spoken else "${answers[target].trimEnd()} $spoken"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Ausarbeiten") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                questions.forEachIndexed { index, question ->
                    Text(question, style = MaterialTheme.typography.bodyLarge)
                    OutlinedTextField(
                        value = answers[index],
                        onValueChange = { answers[index] = it.take(5_000) },
                        trailingIcon = dictate?.let { start -> { ToolButton(Icons.Outlined.Mic, "Sprechen", { target = index; start() }) } },
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onAnswer(questions.zip(answers.toList())) }, enabled = answers.any { it.isNotBlank() }) { Text("Einarbeiten") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}
