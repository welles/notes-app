package dev.welles.notes.feature.tasks.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.welles.notes.core.ui.SectionLabel
import dev.welles.notes.feature.tasks.TaskReminder
import dev.welles.notes.feature.tasks.TaskReminders
import dev.welles.notes.feature.tasks.data.Place
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.atTime
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime

private enum class Adding { Due, AtDay, AtTime, Place }

/**
 * "Erinnerungen" in the task editor: the reminders as chips (× removes one), "+ Am Tag", "+ Datum & Uhrzeit", "+ Ort".
 * [due] is the day they count from (the stored one while the editor shows it), [others] the entries this version does
 * not understand (they count to the limit).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReminderSection(
    reminders: List<TaskReminder>,
    onChange: (List<TaskReminder>) -> Unit,
    due: LocalDate?,
    today: LocalDate,
    places: List<Place>,
    others: Int,
) {
    var adding by remember { mutableStateOf<Adding?>(null) }
    var day by remember { mutableStateOf<LocalDate?>(null) }
    val now = remember { Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    fun name(id: String) = places.firstOrNull { it.id == id }?.name
    fun add(r: TaskReminder) {
        adding = null
        if (r !in reminders) onChange(reminders + r)
    }

    SectionLabel("Erinnerungen")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        reminders.forEachIndexed { index, r ->
            val label = TaskReminders.label(r, today, ::name)
            val resting = when {
                r is TaskReminder.Due && due == null -> true
                r is TaskReminder.Place -> places.firstOrNull { it.id == r.placeId }?.isSet != true
                else -> TaskReminders.isPast(r, due, now)
            }
            InputChip(
                selected = false,
                onClick = { onChange(reminders.filterIndexed { i, _ -> i != index }) },
                label = { Text(label) },
                leadingIcon = { Icon(if (r is TaskReminder.Place) Icons.Outlined.Place else Icons.Outlined.NotificationsNone, null, Modifier.size(18.dp)) },
                trailingIcon = { Icon(Icons.Outlined.Close, "$label entfernen", Modifier.size(18.dp)) },
                modifier = if (resting) Modifier.alpha(0.6f) else Modifier,
            )
        }
        val full = reminders.size + others >= TaskReminders.MAX_COUNT
        for ((kind, label) in listOf(Adding.Due to "Am Tag", Adding.AtDay to "Datum & Uhrzeit", Adding.Place to "Ort")) AssistChip(
            onClick = { adding = kind },
            enabled = !full,
            label = { Text(label) },
            leadingIcon = { Icon(Icons.Outlined.Add, null, Modifier.size(18.dp)) },
        )
    }
    val restingWhy = buildList {
        if (due == null && reminders.any { it is TaskReminder.Due }) add("„Am Tag“ ruht ohne Datum.")
        if (reminders.any { it is TaskReminder.Place && places.firstOrNull { p -> p.id == it.placeId }?.isSet == false }) add("Ein Ort ist noch nicht festgelegt.")
        if (reminders.isNotEmpty()) add("Erinnert wird auf Android.")
    }
    if (restingWhy.isNotEmpty()) Text(restingWhy.joinToString(" "), style = MaterialTheme.typography.bodySmall, color = muted)

    when (adding) {
        Adding.Due -> TimeDialog("Am Tag der Aufgabe", LocalTime(9, 0), withDaysBefore = true, onDismiss = { adding = null }) { time, before ->
            add(TaskReminder.Due(time, before))
        }
        Adding.AtDay -> DayDialog(
            initial = due?.takeIf { it > today } ?: today.plus(DatePeriod(days = 1)),
            today = today,
            onDismiss = { adding = null },
        ) { day = it; adding = Adding.AtTime }
        Adding.AtTime -> TimeDialog("Uhrzeit", LocalTime(9, 0), withDaysBefore = false, onDismiss = { adding = null }) { time, _ ->
            day?.let { add(TaskReminder.At(it.atTime(time))) }
        }
        Adding.Place -> PlaceReminderDialog(places, onDismiss = { adding = null }, onPick = ::add)
        null -> {}
    }
}

private val DAYS_BEFORE = listOf(0 to "am Tag", 1 to "1 Tag vorher", 2 to "2 Tage vorher", 7 to "1 Woche vorher")

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun TimeDialog(title: String, initial: LocalTime, withDaysBefore: Boolean, onDismiss: () -> Unit, onPick: (LocalTime, Int) -> Unit) {
    val state = rememberTimePickerState(initial.hour, initial.minute, is24Hour = true)
    var before by remember { mutableStateOf(0) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                TimePicker(state)
                if (withDaysBefore) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((days, label) in DAYS_BEFORE) FilterChip(selected = before == days, onClick = { before = days }, label = { Text(label) })
                }
            }
        },
        confirmButton = { TextButton(onClick = { onPick(LocalTime(state.hour, state.minute), before) }) { Text("Hinzufügen") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

/** The day of a reminder at a fixed time; days before [today] cannot be picked. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DayDialog(initial: LocalDate, today: LocalDate, onDismiss: () -> Unit, onPick: (LocalDate) -> Unit) {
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
        confirmButton = { TextButton(onClick = { state.selectedDateMillis?.let { onPick(it.date()) } ?: onDismiss() }) { Text("Weiter") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    ) { DatePicker(state, showModeToggle = false) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlaceReminderDialog(places: List<Place>, onDismiss: () -> Unit, onPick: (TaskReminder) -> Unit) {
    var picked by remember { mutableStateOf(places.firstOrNull()?.id) }
    var on by remember { mutableStateOf(TaskReminder.ARRIVE) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Ort") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (places.isEmpty()) Text("Noch keine Orte. Anlegen unter „Orte“ in der Leiste der Aufgaben.", style = MaterialTheme.typography.bodyMedium)
                for (p in places) Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.RadioButton) { picked = p.id },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = picked == p.id, onClick = null, modifier = Modifier.padding(end = 8.dp))
                    Column {
                        Text(p.name, style = MaterialTheme.typography.bodyLarge)
                        if (!p.isSet) Text("Noch nicht festgelegt", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (places.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    FilterChip(selected = on == TaskReminder.ARRIVE, onClick = { on = TaskReminder.ARRIVE }, label = { Text("Beim Ankommen") })
                    FilterChip(selected = on == TaskReminder.LEAVE, onClick = { on = TaskReminder.LEAVE }, label = { Text("Beim Verlassen") })
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { picked?.let { onPick(TaskReminder.Place(it, on)) } }, enabled = picked != null) { Text("Hinzufügen") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

/** Wall-clock time of this device now, to the minute. */
internal fun localNow(): LocalDateTime = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).let {
    LocalDateTime(it.date, LocalTime(it.hour, it.minute))
}
