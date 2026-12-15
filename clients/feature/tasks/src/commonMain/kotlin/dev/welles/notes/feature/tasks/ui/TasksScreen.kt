package dev.welles.notes.feature.tasks.ui

import dev.welles.notes.feature.tasks.TasksAppIcon
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.DragIndicator
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import dev.welles.notes.core.ui.LocalAppScope
import dev.welles.notes.core.ui.LocalSnackbar
import dev.welles.notes.feature.tasks.RecurrenceLabel
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.welles.notes.core.model.Markdown
import dev.welles.notes.core.ui.EmptyState
import dev.welles.notes.core.ui.Navigator
import dev.welles.notes.core.ui.ToolButton
import dev.welles.notes.core.ui.collectAsStateCompat
import dev.welles.notes.core.ui.markdownAnnotated
import dev.welles.notes.feature.tasks.TaskGroup
import dev.welles.notes.feature.tasks.TaskList
import dev.welles.notes.feature.tasks.TaskSort
import dev.welles.notes.feature.tasks.data.Task
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material.icons.filled.Today
import androidx.compose.material.icons.outlined.Today
import androidx.compose.ui.text.font.FontWeight
import dev.welles.notes.feature.tasks.TaskDates
import kotlinx.datetime.LocalDate
import org.koin.compose.koinInject
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberUpdatedState
import dev.welles.notes.feature.tasks.PlaceName
import dev.welles.notes.feature.tasks.data.PlaceRepository
import org.koin.compose.viewmodel.koinViewModel
import dev.welles.notes.feature.tasks.TaskOpenRequests
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import dev.welles.notes.core.ui.pending
import dev.welles.notes.feature.tasks.TaskInput

const val ROUTE_TASKS = "tasks"
const val ROUTE_DONE = "tasks/done"

/**
 * The open tasks of the active context: the input on top, then the tasks (by priority if wanted). Ticking a task
 * strikes it through for a second (tap again to take it back), then it leaves the list. In manual order the grip
 * moves a task (within its priority when grouped). Tasks requested from outside ([TaskOpenRequests]) open in the
 * editor over the list; "+" with an empty field opens the editor for a new task.
 */
@Composable
fun TasksScreen(vm: TasksViewModel = koinViewModel(), openRequests: TaskOpenRequests = koinInject()) {
    val state by vm.state.collectAsStateCompat()
    var text by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<String?>(null) }
    // "+" on an empty field: the editor for a new task (as the widget's "+").
    var creating by remember { mutableStateOf(false) }
    // A newer request replaces the open editor (it saves on leaving).
    LaunchedEffect(openRequests) { openRequests.requests.collect { creating = false; editing = it } }
    // A recurring task ticked off here moved on: where to, with a way back after it has left its place.
    val snackbar = LocalSnackbar.current
    val appScope = LocalAppScope.current ?: rememberCoroutineScope()
    LaunchedEffect(vm) {
        vm.moved.collect { (task, tick) ->
            val next = tick.next ?: return@collect
            appScope.launch {
                snackbar.currentSnackbarData?.dismiss()
                val r = snackbar.showSnackbar("${task.title}: nächstes Mal ${TaskDates().label(next)}", "Rückgängig", duration = SnackbarDuration.Short)
                if (r == SnackbarResult.ActionPerformed) vm.undoTick(tick)
            }
        }
    }
    val manual = state.view.sort == TaskSort.Manual

    // Local order while dragging; stored on drop.
    var groups by remember { mutableStateOf(state.groups) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(state.groups) { if (!dragging) groups = state.groups }
    val listState = rememberLazyListState()
    val reorder = rememberReorderableLazyListState(listState) { from, to ->
        groups = TaskList.move(groups, from.key as? String ?: return@rememberReorderableLazyListState, to.key as? String ?: return@rememberReorderableLazyListState)
    }

    // What the quick entry recognises (day, priority) is underlaid while typing.
    val dateMark = MaterialTheme.colorScheme.primary.copy(alpha = .22f)
    val placeRepository = koinInject<PlaceRepository>()
    val places by remember { placeRepository.all() }.collectAsState(emptyList())
    val placeNames by rememberUpdatedState(places.map { PlaceName(it.id, it.name) })
    val inputMarks = remember(dateMark) { TaskInputMarks(vm::today, dateMark, places = { placeNames }) }

    fun submit() {
        val input = text
        text = ""
        if (input.isNotBlank()) vm.add(input)
    }

    // "+" with nothing typed opens the editor instead; the keyboard's Done stays a no-op then.
    fun plus() {
        if (text.isNotBlank()) submit() else { text = ""; editing = null; creating = true }
    }

    fun drop(id: String, order: List<TaskGroup>) {
        val (after, before) = TaskList.neighbours(order, id) ?: return
        vm.drop(id, after, before)
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        // The field stays at the top while the list scrolls: it is the only way to add a task here.
        Column(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = { Text("Neue Aufgabe") },
                visualTransformation = inputMarks,
                singleLine = true,
                trailingIcon = { ToolButton(Icons.Filled.Add, "Hinzufügen", ::plus) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f),
                state = listState,
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                if (!state.loading && groups.isEmpty()) item(key = "empty") {
                    EmptyState(TasksAppIcon, "Keine Aufgaben", Modifier.fillParentMaxHeight(0.6f), scrollable = false, tint = Color.Unspecified)
                }
                // Groups by priority without headings: the boxes' colours tell them apart, a gap separates them.
                groups.forEachIndexed { i, group ->
                    if (i > 0) item(key = "gap-${group.priority}") { Spacer(Modifier.height(16.dp)) }
                    items(group.tasks, key = { it.id }) { task ->
                        ReorderableItem(reorder, key = task.id, enabled = manual) { isDragging ->
                            Surface(tonalElevation = if (isDragging) 4.dp else 0.dp, shadowElevation = if (isDragging) 4.dp else 0.dp) {
                                TaskRow(
                                    task = task,
                                    lingering = task.id in state.lingering,
                                    today = state.today,
                                    onToggle = { vm.toggle(task) },
                                    onOpen = { editing = task.id },
                                    grip = if (!manual) null else Modifier.draggableHandle(
                                        onDragStarted = { dragging = true },
                                        onDragStopped = { dragging = false; drop(task.id, groups) },
                                    ).semantics {
                                        // Screen readers and keyboards cannot drag: the same move as actions.
                                        val list = group.tasks
                                        val i = list.indexOfFirst { it.id == task.id }
                                        customActions = listOfNotNull(
                                            if (i > 0) CustomAccessibilityAction("Nach oben") { vm.drop(task.id, list.getOrNull(i - 2)?.id, list[i - 1].id); true } else null,
                                            if (i in 0 until list.lastIndex) CustomAccessibilityAction("Nach unten") { vm.drop(task.id, list[i + 1].id, list.getOrNull(i + 2)?.id); true } else null,
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Keyed: the editor's fields belong to one task.
    editing?.let { id -> key(id) { TaskEditorDialog(id, onClose = { editing = null }) } }
    if (creating) TaskEditorDialog(null, onClose = { creating = false })
}

/** Box (priority colour), icon, title, first line of the description, the planned day; the grip in manual order. */
@Composable
internal fun TaskRow(task: Task, lingering: Boolean, onToggle: () -> Unit, onOpen: () -> Unit, grip: Modifier? = null, today: LocalDate? = null) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val color = PriorityColors.of(task.priority)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 4.dp, end = if (grip == null) 16.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = lingering || task.completed,
            onCheckedChange = { onToggle() },
            colors = CheckboxDefaults.colors(checkedColor = color, uncheckedColor = color),
            modifier = Modifier.pending(task.inputPending && !task.completed && !lingering)
                .semantics { contentDescription = "${task.title} erledigt" + (task.priority?.let { ", Priorität $it" } ?: "") },
        )
        Row(
            Modifier.weight(1f).heightIn(min = 48.dp).clickable(onClickLabel = "${task.title} bearbeiten", role = Role.Button, onClick = onOpen),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TaskSymbol(task.icon, 24.dp)
            Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                Text(
                    task.title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (lingering) muted else MaterialTheme.colorScheme.onSurface,
                    textDecoration = if (lingering || task.completed) TextDecoration.LineThrough else null,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                descriptionPreview(task.description)?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (!task.completed) task.dueDate?.let { due ->
                val dates = remember { TaskDates() }
                // Keyed to the list's day, so the label turns at midnight.
                val (label, isToday) = remember(due, today) { dates.label(due) to dates.isDue(due) }
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isToday) MaterialTheme.colorScheme.primary else muted,
                    fontWeight = if (isToday) FontWeight.SemiBold else null,
                    maxLines = 1,
                )
                if (task.repeats) Icon(Icons.Outlined.Repeat, task.recurrence?.label() ?: RecurrenceLabel.UNKNOWN, Modifier.size(14.dp), tint = muted)
            }
            if (!task.completed && (task.reminders.isNotEmpty() || task.remindersUnknown > 0))
                Icon(Icons.Outlined.NotificationsNone, "Mit Erinnerung", Modifier.size(14.dp), tint = muted)
        }
        if (grip != null) Box(grip.size(48.dp), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.DragIndicator, "Verschieben", tint = muted)
        }
    }
}

/** The first line of the rendered description (markup removed). */
fun descriptionPreview(description: String?): String? =
    description?.let { markdownAnnotated(Markdown.withoutImages(it)).text.lineSequence().map { l -> l.trim() }.firstOrNull { l -> l.isNotEmpty() } }

/** Top bar of the list: sorting and grouping, and the completed tasks. */
@Composable
fun TasksTopBarActions(navigator: Navigator, vm: TasksViewModel = koinViewModel()) {
    val state by vm.state.collectAsStateCompat()
    var open by remember { mutableStateOf(false) }
    val today = state.view.todayOnly
    IconToggleButton(today, { vm.setView(state.view.copy(todayOnly = it)) }) {
        Icon(if (today) Icons.Filled.Today else Icons.Outlined.Today, "Heute", tint = if (today) MaterialTheme.colorScheme.primary else LocalContentColor.current)
    }
    Box {
        ToolButton(Icons.AutoMirrored.Outlined.Sort, "Sortieren", { open = true })
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem(
                text = { Text("Nach Priorität") },
                trailingIcon = { Switch(state.view.groupByPriority, null) },
                onClick = { vm.setView(state.view.copy(groupByPriority = !state.view.groupByPriority)) },
            )
            HorizontalDivider()
            for (sort in TaskSort.entries) DropdownMenuItem(
                text = { Text(sort.label) },
                trailingIcon = { if (state.view.sort == sort) Icon(Icons.Filled.Check, "gewählt") },
                onClick = { open = false; vm.setView(state.view.copy(sort = sort)) },
            )
        }
    }
    ToolButton(Icons.Outlined.Place, "Orte", { navigator.navigate(ROUTE_PLACES) })
    ToolButton(Icons.Outlined.DoneAll, "Erledigt", { navigator.navigate(ROUTE_DONE) })
}

/**
 * Underlays what [TaskInput] recognises: day, time and place in [dateMark], the priority in its colour. [previous]: the title before an
 * edit (in the editor), whose day and priority words stay text.
 */
internal class TaskInputMarks(
    private val today: () -> LocalDate,
    private val dateMark: Color,
    private val previous: () -> String? = { null },
    private val places: () -> List<PlaceName> = { emptyList() },
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val parsed = TaskInput.parse(text.text, today(), previous(), localNow().time, places())
        if (parsed.spans.isEmpty()) return TransformedText(text, OffsetMapping.Identity)
        val marked = buildAnnotatedString {
            append(text)
            for (s in parsed.spans) {
                val color = if (s.kind == TaskInput.Kind.Priority) PriorityColors.of(parsed.priority).copy(alpha = .3f) else dateMark
                // A recurrence and a place like a day, underlined (as on the web).
                val underline = s.kind == TaskInput.Kind.Recurrence || s.kind == TaskInput.Kind.Place
                val style = if (underline) SpanStyle(background = color, textDecoration = TextDecoration.Underline) else SpanStyle(background = color)
                addStyle(style, s.start, s.end)
            }
        }
        return TransformedText(marked, OffsetMapping.Identity)
    }

    override fun equals(other: Any?) = other is TaskInputMarks && other.dateMark == dateMark
    override fun hashCode() = dateMark.hashCode()
}
