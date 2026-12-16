package dev.welles.notes.feature.tasks.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.welles.notes.core.ui.ColorDot
import dev.welles.notes.core.ui.LocalAppScope
import dev.welles.notes.core.ui.LocalSnackbar
import dev.welles.notes.core.ui.MarkdownHighlighter
import dev.welles.notes.core.ui.MoveToContextDialog
import dev.welles.notes.core.ui.SectionLabel
import dev.welles.notes.core.ui.ToolButton
import dev.welles.notes.core.ui.collectAsStateCompat
import dev.welles.notes.core.ui.ImageButton
import dev.welles.notes.core.ui.ImageThumbnails
import dev.welles.notes.core.ui.MarkdownContent
import dev.welles.notes.core.ui.pasteImages
import dev.welles.notes.core.ui.rememberImageInsertion
import dev.welles.notes.feature.tasks.data.TaskEdit
import kotlinx.coroutines.flow.flowOf
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.EventBusy
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.rememberDatePickerState
import dev.welles.notes.feature.tasks.TaskDates
import dev.welles.notes.feature.tasks.TaskInput
import dev.welles.notes.feature.tasks.EditorTitle
import dev.welles.notes.feature.tasks.RecurrenceInput
import dev.welles.notes.feature.tasks.RecurrenceLabel
import dev.welles.notes.feature.tasks.TaskRecurrence
import dev.welles.notes.feature.tasks.TaskReminder
import dev.welles.notes.feature.tasks.TaskReminders
import dev.welles.notes.feature.tasks.PlaceName
import dev.welles.notes.feature.tasks.data.PlaceRepository
import org.koin.compose.koinInject
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material3.Switch
import androidx.compose.ui.text.input.ImeAction
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime

/** Priority chips: P1–P3 and none. */
private val PRIORITY_CHOICES = listOf(1, 2, 3, null)

/**
 * Creating and editing a task: title, priority, description (Markdown, edit or preview). Closing in any way (Fertig,
 * back, tap next to it, Enter in the title) saves; [id] null creates a new task in the active context (only with a title), unless
 * "Abbrechen" drops it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TaskEditorDialog(id: String?, onClose: () -> Unit, initialTitle: String = "") {
    val vm: TaskEditorViewModel = koinViewModel()
    val contexts by vm.contextList.collectAsStateCompat()
    val live by remember(id) { id?.let(vm::observe) ?: flowOf(null) }.collectAsState(null)
    val snackbar = LocalSnackbar.current
    // Snackbars outlive the editor (it closes before "Rückgängig" can be tapped).
    val scope = LocalAppScope.current ?: rememberCoroutineScope()
    var loaded by remember { mutableStateOf(id == null) }
    var title by remember { mutableStateOf(if (id == null) initialTitle.trim() else "") }
    var priority by remember { mutableStateOf<Int?>(null) }
    val dates = remember { TaskDates() }
    var due by remember { mutableStateOf<LocalDate?>(null) }
    // How the day was shown (a past day as today): only a real change is written (opening a task must not be an edit
    // that could win over a newer one from elsewhere).
    var shownDue by remember { mutableStateOf<LocalDate?>(null) }
    var shownTitle by remember { mutableStateOf("") }
    var shownPriority by remember { mutableStateOf<Int?>(null) }
    var picking by remember { mutableStateOf(false) }
    var pickingUntil by remember { mutableStateOf(false) }
    // "Als Text lassen": the title stays as typed, for the rest of this editor.
    var keepText by remember { mutableStateOf(false) }
    var recurrence by remember { mutableStateOf<TaskRecurrence?>(null) }
    var recurrenceChanged by remember { mutableStateOf(false) }
    // It repeats by a rule this version does not understand: kept unless changed here.
    var repeatsUnknown by remember { mutableStateOf(false) }
    var repeatText by remember { mutableStateOf("") }
    var repeatError by remember { mutableStateOf(false) }
    var reminders by remember { mutableStateOf(emptyList<TaskReminder>()) }
    var remindersChanged by remember { mutableStateOf(false) }
    var remindersUnknown by remember { mutableStateOf(0) }
    // The stored day: a past one is shown as today, but reminders on the day count from the day itself.
    var storedDue by remember { mutableStateOf<LocalDate?>(null) }
    val placeRepository = koinInject<PlaceRepository>()
    // Null until loaded: before, a place reminder would read as one whose place is gone.
    val places by remember { placeRepository.all() }.collectAsState(null)
    var descriptionField by remember { mutableStateOf(TextFieldValue("")) }
    val description = descriptionField.text
    var preview by remember { mutableStateOf(false) }
    var contextId by remember { mutableStateOf<String?>(null) }
    // Deleted or moved: nothing more to save on closing.
    var finished by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }

    LaunchedEffect(id) {
        if (id == null) due = vm.newTaskDay()
        else vm.load(id).also {
            // Gone meanwhile (deleted elsewhere, a stale widget): nothing to show.
            if (it == null) { finished = true; onClose(); return@LaunchedEffect }
        }?.let { t ->
            shownDue = dates.effective(t.dueDate); shownTitle = t.title; shownPriority = t.priority
            recurrence = t.recurrence; repeatsUnknown = t.repeats && t.recurrence == null
            reminders = t.reminders; remindersUnknown = t.remindersUnknown; storedDue = t.dueDate
            title = t.title; priority = t.priority; due = shownDue; descriptionField = t.description.orEmpty().let { TextFieldValue(it, TextRange(it.length)) }; contextId = t.contextId
            preview = !t.description.isNullOrBlank()
        }
        loaded = true
        if (id == null) runCatching { focus.requestFocus() }
    }

    // "Heute" turned on while a new task is open (a widget's "+" does that, but is ignored while this editor is open):
    // without a day it would vanish from the list on saving, so it takes today.
    LaunchedEffect(id) {
        if (id == null) vm.todayOnly.collect { on -> if (on && due == null) due = dates.today }
    }

    // Changed elsewhere while open (the server's AI reading the quick entry): fields not touched here follow.
    LaunchedEffect(live?.title, live?.priority, live?.dueDate, live?.reminders) {
        val t = live ?: return@LaunchedEffect
        if (!loaded) return@LaunchedEffect
        if (title.trim() == shownTitle) { title = t.title; shownTitle = t.title }
        if (priority == shownPriority) { priority = t.priority; shownPriority = t.priority }
        val day = dates.effective(t.dueDate)
        if (due == shownDue) { due = day; shownDue = day; storedDue = t.dueDate }
        if (!remindersChanged) { reminders = t.reminders; remindersUnknown = t.remindersUnknown }
    }

    // The title before this edit: its day and priority words stay text, only newly typed ones count (null: a new task).
    fun previousTitle() = if (id == null) null else shownTitle
    // A title written here is read like the quick entry: a day, priority or recurrence in it is taken out and set
    // (EditorTitle), unless "Als Text lassen" was tapped.
    fun placeNames() = places.orEmpty().map { PlaceName(it.id, it.name) }
    fun recognised() = if (keepText || (id != null && title.trim() == shownTitle)) null
        else EditorTitle.recognise(title, previousTitle(), dates.today, due, localNow().time, placeNames())
    fun edit(): TaskEdit = EditorTitle.merge(
        TaskEdit(
            title, descriptionField.text, priority, due,
            dueDateChanged = id == null || due != shownDue,
            titleChanged = id == null || title.trim() != shownTitle,
            priorityChanged = id == null || priority != shownPriority,
            recurrence = recurrence,
            recurrenceChanged = recurrenceChanged,
            reminders = reminders,
            remindersChanged = remindersChanged,
        ),
        recognised(),
    )
    // A recurrence from words (as in the quick entry): days in them count from today, it begins on the task's day (at the
    // earliest today), and its first day becomes the task's.
    fun setRepeat(words: String?) {
        repeatError = false
        if (words == null) { recurrence = null; recurrenceChanged = true; return }
        val text = words.trim()
        if (text.isEmpty()) return
        val found = RecurrenceInput.find(text, dates.today)?.takeIf { it.start == 0 && it.end >= text.length }
        if (found == null) { repeatError = true; return }
        val r = due?.takeIf { it > dates.today }?.let(found::startingOn) ?: found.recurrence
        recurrence = r
        recurrenceChanged = true
        repeatText = ""
        due = r.start
    }

    val images = rememberImageInsertion(descriptionField, { descriptionField = it }) {
        scope.launch { snackbar.showSnackbar("Bild konnte nicht eingefügt werden", duration = SnackbarDuration.Short) }
    }

    // Reads the states at dispose time: a handler that sets `finished` and closes in the same event removes the
    // dialog before it recomposes.
    DisposableEffect(id) {
        onDispose { if (loaded && !finished) vm.save(id, edit()) }
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            tonalElevation = 6.dp,
            modifier = Modifier.padding(16.dp).imePadding().widthIn(max = 560.dp).fillMaxWidth(),
        ) {
            val ink = MaterialTheme.colorScheme.onSurface
            val highlighter = remember(ink) { MarkdownHighlighter(ink) }
            // What the title says is underlaid as in the quick entry, and set on saving.
            val dateMark = MaterialTheme.colorScheme.primary.copy(alpha = .22f)
            val titleMarks = remember(dateMark) { TaskInputMarks({ dates.today }, dateMark, ::previousTitle, ::placeNames) }
            val shownMarks = if (keepText) androidx.compose.ui.text.input.VisualTransformation.None else titleMarks
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    live?.icon?.let { TaskSymbol(it, 32.dp) }
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it.replace('\n', ' ') },
                        label = { Text("Titel") },
                        visualTransformation = shownMarks,
                        supportingText = recognised()?.let { p -> {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(recognisedLabel(p, dates) { id -> places?.firstOrNull { it.id == id }?.name }, Modifier.weight(1f))
                                Text("Als Text lassen", color = MaterialTheme.colorScheme.primary, modifier = Modifier.clickable { keepText = true }.padding(start = 8.dp))
                            }
                        } },
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { onClose() }),
                        // Enter saves, as "Fertig": the soft keyboard's key is Done, a hardware key is caught before it types.
                        modifier = Modifier.weight(1f).focusRequester(focus).onPreviewKeyEvent { e ->
                            val enter = e.key == Key.Enter || e.key == Key.NumPadEnter
                            if (enter && e.type == KeyEventType.KeyDown) onClose()
                            enter
                        },
                    )
                }
                SectionLabel("Priorität")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (p in PRIORITY_CHOICES) FilterChip(
                        selected = priority == p,
                        onClick = { priority = p },
                        label = { Text(if (p == null) "Keine" else "P$p") },
                        leadingIcon = { ColorDot(PriorityColors.of(p), size = 10) },
                    )
                }
                SectionLabel("Datum")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val today = dates.today
                    val tomorrow = dates.tomorrow
                    FilterChip(selected = due == today, onClick = { due = today }, label = { Text("Heute") })
                    FilterChip(selected = due == tomorrow, onClick = { due = tomorrow }, label = { Text("Morgen") })
                    val other = due?.takeIf { it != today && it != tomorrow }
                    FilterChip(
                        selected = other != null,
                        onClick = { picking = true },
                        label = { Text(other?.let(dates::label) ?: "Datum") },
                        leadingIcon = { Icon(Icons.Outlined.Event, null, Modifier.size(18.dp)) },
                    )
                    FilterChip(selected = due == null, onClick = { due = null }, label = { Text("Ohne") })
                }
                SectionLabel("Wiederholen")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val weekday = RecurrenceLabel.weekdayName((due ?: dates.today).dayOfWeek)
                    for ((words, label) in listOf(null to "Nie", "jeden Tag" to "Täglich", "werktags" to "Werktags", "jeden $weekday" to "Jeden $weekday",
                        "jeden Monat" to "Monatlich", "jedes Jahr" to "Jährlich")) {
                        FilterChip(
                            selected = if (words == null) recurrence == null && !(repeatsUnknown && !recurrenceChanged) else recurrence?.input == words,
                            onClick = { setRepeat(words) },
                            label = { Text(label) },
                            leadingIcon = if (words == null) null else { { Icon(Icons.Outlined.Repeat, null, Modifier.size(18.dp)) } },
                        )
                    }
                }
                OutlinedTextField(
                    value = repeatText,
                    onValueChange = { repeatText = it.replace('\n', ' '); repeatError = false },
                    placeholder = { Text("z. B. jeden ersten Donnerstag") },
                    singleLine = true,
                    isError = repeatError,
                    supportingText = if (repeatError) { { Text("Nicht erkannt") } } else null,
                    keyboardActions = KeyboardActions(onDone = { setRepeat(repeatText) }),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    trailingIcon = { ToolButton(Icons.Outlined.Check, "Übernehmen", { setRepeat(repeatText) }, enabled = repeatText.isNotBlank()) },
                    modifier = Modifier.fillMaxWidth(),
                )
                recurrence?.let { r ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(r.label(), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            if (r.understood?.isPlainInterval == true) {
                                Text("ab Erledigung", style = MaterialTheme.typography.bodySmall)
                                Switch(checked = r.afterDone, onCheckedChange = { afterDone ->
                                    recurrence = r.copy(from = if (afterDone) TaskRecurrence.FROM_DONE else TaskRecurrence.FROM_DUE, start = due ?: dates.today).anchored()
                                    recurrenceChanged = true
                                })
                            }
                        }
                        val next = due?.let { r.preview(it, 3) }.orEmpty()
                        if (next.isNotEmpty()) Text(
                            "Danach: " + next.joinToString(", ") { dates.label(it) } + if (r.afterDone) " (wenn am Tag erledigt)" else "",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (due == null) Text("Ohne Datum entfällt die Wiederholung.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        r.understood?.let { understood ->
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("Endet", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                FilterChip(selected = understood.until == null, onClick = { recurrence = r.withUntil(null); recurrenceChanged = true }, label = { Text("Nie") })
                                FilterChip(
                                    selected = understood.until != null,
                                    onClick = { pickingUntil = true },
                                    label = { Text(understood.until?.let { "Am " + RecurrenceLabel.date(it) } ?: "Am …") },
                                    leadingIcon = { Icon(Icons.Outlined.EventBusy, null, Modifier.size(18.dp)) },
                                )
                            }
                        }
                    }
                } ?: run {
                    if (repeatsUnknown && !recurrenceChanged) Text(RecurrenceLabel.UNKNOWN, style = MaterialTheme.typography.bodyMedium)
                }
                live?.lastDoneAt?.let(::localDay)?.let { last ->
                    Text("Zuletzt erledigt am ${RecurrenceLabel.date(last)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                places?.let { loadedPlaces -> ReminderSection(
                    reminders, { reminders = it; remindersChanged = true },
                    due = if (due == shownDue && id != null) storedDue else due, today = dates.today, places = loadedPlaces, others = remindersUnknown,
                ) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel("Beschreibung", Modifier.weight(1f))
                    if (preview) ToolButton(Icons.Outlined.Edit, "Bearbeiten", { preview = false })
                    else {
                        ImageButton(images.picker)
                        ToolButton(Icons.Outlined.Visibility, "Vorschau", { preview = true }, enabled = description.isNotBlank())
                    }
                }
                if (preview) MarkdownContent(
                    description,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { preview = false },
                )
                else OutlinedTextField(
                    value = descriptionField,
                    onValueChange = { descriptionField = it },
                    // On the dialog's surface, not sticky paper: faded markup from the text colour there.
                    visualTransformation = highlighter,
                    minLines = 4,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp).pasteImages(images.paste),
                )
                if (!preview) ImageThumbnails(description, onClick = { image -> descriptionField = descriptionField.copy(selection = TextRange(image.end)) })
                live?.input?.takeIf { it != live?.title }?.let { input ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Originaleingabe", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(input, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (id != null) {
                        ToolButton(Icons.Outlined.Brush, "Icon neu zeichnen", { vm.redrawIcon(id) }, enabled = live?.icon != null)
                        if (contexts.size > 1) ToolButton(Icons.Outlined.DriveFileMove, "In Kontext verschieben", { moving = true })
                        val repeating = live?.let { it.repeats && !it.completed } == true
                        if (repeating) ToolButton(Icons.Outlined.DoneAll, "Endgültig erledigen", {
                            finished = true
                            vm.finish(id, edit()) { tick ->
                                scope.launch {
                                    snackbar.currentSnackbarData?.dismiss()
                                    val r = snackbar.showSnackbar("Endgültig erledigt", "Rückgängig", duration = SnackbarDuration.Short)
                                    if (r == SnackbarResult.ActionPerformed) vm.undo(tick)
                                }
                            }
                            onClose()
                        })
                        if (repeating && live?.let { t -> t.recurrence?.nextSkipping(t.dueDate, dates.today) } != null) ToolButton(Icons.Outlined.SkipNext, "Diesen Termin überspringen", {
                            finished = true
                            vm.skip(id, edit()) { tick ->
                                scope.launch {
                                    snackbar.currentSnackbarData?.dismiss()
                                    val r = snackbar.showSnackbar("Übersprungen, nächster Termin: ${dates.label(tick.next!!)}", "Rückgängig", duration = SnackbarDuration.Short)
                                    if (r == SnackbarResult.ActionPerformed) vm.undo(tick)
                                }
                            }
                            onClose()
                        })
                        ToolButton(Icons.Outlined.Delete, "Löschen", {
                            finished = true
                            vm.delete(id)
                            onClose()
                            scope.launch {
                                snackbar.currentSnackbarData?.dismiss()
                                val r = snackbar.showSnackbar("Aufgabe gelöscht", "Rückgängig", duration = SnackbarDuration.Short)
                                if (r == SnackbarResult.ActionPerformed) vm.restore(id)
                            }
                        })
                    }
                    Spacer(Modifier.weight(1f))
                    // A new task can be dropped: closing saves it otherwise.
                    if (id == null) TextButton(onClick = { finished = true; onClose() }) { Text("Abbrechen") }
                    TextButton(onClick = onClose) { Text("Fertig") }
                }
            }
        }
    }

    if (picking) DuePicker(due ?: dates.today, dates.today, onPick = { due = it; picking = false }, onDismiss = { picking = false })
    // The end: from the task's day on (at least today); the recurrence would end before it otherwise.
    val ending = recurrence
    if (pickingUntil && ending != null) {
        val r = ending
        val earliest = due?.takeIf { it > dates.today } ?: dates.today
        val initial = r.understood?.until?.takeIf { it >= earliest } ?: earliest
        DuePicker(initial, earliest, onPick = { recurrence = r.withUntil(it); recurrenceChanged = true; pickingUntil = false }, onDismiss = { pickingUntil = false })
    }

    if (moving && id != null) {
        MoveToContextDialog(contexts, exclude = contextId, onPick = { target ->
            val from = contextId
            moving = false
            finished = true
            vm.saveAndMove(id, edit(), target)
            onClose()
            scope.launch {
                snackbar.currentSnackbarData?.dismiss()
                val r = snackbar.showSnackbar("Aufgabe verschoben", "Rückgängig", duration = SnackbarDuration.Short)
                if (r == SnackbarResult.ActionPerformed && from != null) vm.moveTo(id, from)
            }
        }, onDismiss = { moving = false })
    }
}

/** What saving takes from the title: "Erkannt: Morgen · P2 · Jeden Montag · Am Tag um 15:00". */
private fun recognisedLabel(parsed: TaskInput.Parsed, dates: TaskDates, placeName: (String) -> String?): String =
    "Erkannt: " + listOfNotNull(
        parsed.dueDate?.takeIf { parsed.recurrence == null }?.let(dates::label),
        parsed.priority?.let { "P$it" },
        parsed.recurrence?.label(),
    ).plus(parsed.reminders.map { TaskReminders.label(it, dates.today, placeName) }).joinToString(" · ")

/** The local day of an ISO moment (`lastDoneAt`). */
private fun localDay(iso: String): LocalDate? = runCatching { Instant.parse(iso).toLocalDateTime(TimeZone.currentSystemDefault()).date }.getOrNull()

/** The calendar for any other day; days before [today] cannot be picked. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DuePicker(initial: LocalDate, today: LocalDate, onPick: (LocalDate) -> Unit, onDismiss: () -> Unit) {
    // The picker counts in UTC milliseconds of midnight.
    fun LocalDate.millis() = atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()
    fun Long.date() = Instant.fromEpochMilliseconds(this).toLocalDateTime(TimeZone.UTC).date
    val first = today.millis()
    val state = rememberDatePickerState(
        initialSelectedDateMillis = initial.millis(),
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis >= first
            override fun isSelectableYear(year: Int) = year >= today.year
        },
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = { state.selectedDateMillis?.let { onPick(it.date()) } ?: onDismiss() }) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    ) { DatePicker(state, showModeToggle = false) }
}
