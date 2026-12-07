package dev.welles.notes.core.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.welles.notes.core.data.NotesContext

/**
 * Single choice of one context (e.g. which context a widget shows): one radio row per context with its accent dot.
 * Put the surrounding list in a `selectableGroup()`.
 */
fun LazyListScope.contextChoices(contexts: List<NotesContext>, chosen: String?, onChoose: (String) -> Unit) {
    items(contexts, key = { it.id }) { c ->
        val selected = c.id == chosen
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(MaterialTheme.shapes.medium)
                .selectable(selected, role = Role.RadioButton) { onChoose(c.id) }.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ColorDot(NoteColors.accent(c.color), size = 16)
            Spacer(Modifier.width(16.dp))
            Text(c.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (selected) Icon(Icons.Filled.Check, "gewählt", tint = MaterialTheme.colorScheme.primary)
        }
    }
}
