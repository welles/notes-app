package dev.welles.notes.feature.ideas.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.welles.notes.core.ui.EmptyState
import dev.welles.notes.core.ui.Navigator
import dev.welles.notes.core.ui.SectionLabel
import dev.welles.notes.core.ui.ToolButton
import dev.welles.notes.core.ui.collectAsStateCompat
import dev.welles.notes.feature.ideas.data.Idea
import dev.welles.notes.feature.ideas.data.IdeaStates
import dev.welles.notes.feature.ideas.data.IdeaText
import org.koin.compose.viewmodel.koinViewModel

const val ROUTE_IDEAS = "ideas"
const val ROUTE_ARCHIVE = "ideas/archive"

/** The list with [id] open in the editor (from outside, e.g. a widget); each call opens it anew, once. */
fun ideaRoute(id: String) = "$ROUTE_IDEAS?open=$id&at=${kotlin.time.Clock.System.now().toEpochMilliseconds()}"

/**
 * The living ideas of the active context, last touched first: the field on top (Enter keeps it, "+" with nothing typed
 * opens the editor), short ideas as a line, longer ones as a card. An idea opens in the editor over the list.
 */
@Composable
fun IdeasScreen(open: String? = null, request: String? = null, vm: IdeasViewModel = koinViewModel()) {
    val ideas by vm.living.collectAsStateCompat()
    var text by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    // Once per request: the route stays while the list is shown (back from the archive must not open it again).
    LaunchedEffect(open, request) {
        val key = "$open@$request"
        if (open != null && vm.opened != key) {
            vm.opened = key
            creating = false
            editing = open
        }
    }
    // Something in the field was said: the server's AI cleans the idea up (what was said stays in the history).
    var dictated by remember { mutableStateOf(false) }

    // Spoken text lands in the field, to be read over before it is kept.
    val dictate = rememberDictation { spoken ->
        text = if (text.isBlank()) spoken else "${text.trimEnd()} $spoken"
        dictated = true
    }

    fun submit() {
        val input = text
        val said = dictated
        text = ""
        dictated = false
        if (input.isNotBlank()) vm.add(input, dictated = said)
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it; if (it.isBlank()) dictated = false },
                placeholder = { Text("Neue Idee") },
                singleLine = true,
                trailingIcon = {
                    Row {
                        if (dictate != null && text.isEmpty()) ToolButton(Icons.Outlined.Mic, "Sprechen", dictate)
                        ToolButton(Icons.Filled.Add, "Hinzufügen", { if (text.isNotBlank()) submit() else { editing = null; creating = true } })
                    }
                },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            IdeaList(ideas, empty = "Keine Ideen", onOpen = { editing = it.id }, modifier = Modifier.weight(1f))
        }
    }

    editing?.let { id -> key(id) { IdeaEditorDialog(id, onClose = { editing = null }, onOpen = { editing = it }) } }
    if (creating) IdeaEditorDialog(null, onClose = { creating = false }, onOpen = { creating = false; editing = it })
}

/** The archive: implemented and released ideas, last touched first. */
@Composable
fun ArchiveScreen(vm: IdeasViewModel = koinViewModel()) {
    val ideas by vm.archived.collectAsStateCompat()
    var editing by remember { mutableStateOf<String?>(null) }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        IdeaList(ideas, empty = "Archiv leer", heading = "Archiv", onOpen = { editing = it.id }, modifier = Modifier.widthIn(max = 640.dp).fillMaxSize())
    }
    editing?.let { id -> key(id) { IdeaEditorDialog(id, onClose = { editing = null }, onOpen = { editing = it }) } }
}

@Composable
private fun IdeaList(ideas: List<Idea>?, empty: String, onOpen: (Idea) -> Unit, modifier: Modifier, heading: String? = null) {
    LazyColumn(modifier.fillMaxWidth(), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        heading?.let { item(key = "heading") { SectionLabel(it, Modifier.padding(start = 4.dp, top = 16.dp, bottom = 4.dp)) } }
        if (ideas != null && ideas.isEmpty()) item(key = "empty") {
            EmptyState(Icons.Outlined.Lightbulb, empty, Modifier.fillParentMaxHeight(0.6f), scrollable = false)
        }
        items(ideas.orEmpty(), key = { it.id }) { IdeaRow(it, onOpen = { onOpen(it) }) }
    }
}

/** Icon, title and a preview: a line for a short idea, a card with more of the text for a longer one. */
@Composable
internal fun IdeaRow(idea: Idea, onOpen: () -> Unit) {
    val long = remember(idea.title, idea.content) { IdeaText.isLong(idea.title, idea.content) }
    val preview = remember(idea.title, idea.content) { IdeaText.lines(idea.title, idea.content).take(if (long) 6 else 1).joinToString(" · ").ifEmpty { null } }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        shape = MaterialTheme.shapes.medium,
        tonalElevation = if (long) 2.dp else 0.dp,
        modifier = Modifier.fillMaxWidth().clickable(onClickLabel = "${idea.displayTitle} öffnen", role = Role.Button, onClick = onOpen),
    ) {
        Row(Modifier.heightIn(min = 52.dp).padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = if (long) Alignment.Top else Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            IdeaSymbol(idea.icon, if (long) 32.dp else 24.dp)
            Column(Modifier.weight(1f)) {
                Text(
                    idea.displayTitle.ifEmpty { "Idee" },
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (long) FontWeight.SemiBold else null,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                preview?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = muted, maxLines = if (long) 3 else 1, overflow = TextOverflow.Ellipsis) }
            }
            IdeaStates.label(idea.state)?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = muted) }
        }
    }
}

/** Top bar of the list: the archive. */
@Composable
fun IdeasTopBarActions(navigator: Navigator) = ToolButton(Icons.Outlined.Inventory2, "Archiv", { navigator.navigate(ROUTE_ARCHIVE) })
