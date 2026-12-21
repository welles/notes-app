package dev.welles.notes.feature.checklists.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.welles.notes.feature.checklists.data.MAX_TITLE
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * A field at the end of a list to add to it: "Fertig" on the keyboard adds and keeps the field ready for the next one.
 * With [alsoInTemplate] (a run that has a template) the switch "auch in Vorlage" shows while the field is in use.
 */
@Composable
fun AddRow(placeholder: String, onAdd: (String) -> Unit, modifier: Modifier = Modifier, alsoInTemplate: Boolean? = null, onAlsoInTemplate: (Boolean) -> Unit = {}) {
    var text by remember { mutableStateOf("") }
    var focused by remember { mutableStateOf(false) }
    fun submit() {
        val t = text.trim()
        if (t.isNotEmpty()) onAdd(t)
        text = ""
    }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextField(
            value = text,
            onValueChange = { if (it.length <= MAX_TITLE) text = it.replace('\n', ' ') },
            placeholder = { Text(placeholder) },
            leadingIcon = { Icon(Icons.Filled.Add, null) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ),
            modifier = Modifier.weight(1f).onFocusChanged { focused = it.hasFocus },
        )
        if (alsoInTemplate != null && (focused || text.isNotEmpty())) Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(alsoInTemplate, onAlsoInTemplate)
            Text("auch in Vorlage", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(end = 8.dp))
        }
    }
}

/**
 * A row that can be swiped sideways with a finger, like mails in Gmail: far enough to the right calls [onRight], to the
 * left [onLeft]; it springs back either way. The colour behind shows what letting go would do.
 */
@Composable
fun SwipeRow(onRight: () -> Unit, onLeft: () -> Unit, rightColor: Color, leftColor: Color, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val offset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var width by remember { mutableStateOf(1) }
    val threshold = minOf(width * 0.3f, 300f)
    val armed = abs(offset.value) >= threshold
    Box(modifier.fillMaxWidth().onSizeChanged { width = it.width }) {
        val behind = when {
            offset.value > 0 -> rightColor.copy(alpha = if (armed) 0.35f else 0.15f)
            offset.value < 0 -> leftColor.copy(alpha = if (armed) 0.35f else 0.15f)
            else -> Color.Transparent
        }
        Box(Modifier.matchParentSize().background(behind))
        Box(
            Modifier
                .offset { IntOffset(offset.value.roundToInt(), 0) }
                .draggable(
                    rememberDraggableState { delta -> scope.launch { offset.snapTo(offset.value + delta) } },
                    Orientation.Horizontal,
                    onDragStopped = {
                        val v = offset.value
                        if (abs(v) >= threshold) { if (v > 0) onRight() else onLeft() }
                        offset.animateTo(0f)
                    },
                ),
        ) { content() }
    }
}

/** The minimum height of a row that can be tapped. */
val RowHeight = Modifier.heightIn(min = 48.dp)
