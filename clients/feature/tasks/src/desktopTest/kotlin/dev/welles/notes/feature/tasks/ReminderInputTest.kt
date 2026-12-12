package dev.welles.notes.feature.tasks

import dev.welles.notes.core.model.NotesJson
import dev.welles.notes.feature.tasks.data.TaskEdit
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Same cases as the server's ReminderInputTests (`api/task-reminder-input-cases.json`). */
class ReminderInputTest {
    @Test
    fun shared_cases_match_the_server() {
        val doc = NotesJson.parseToJsonElement(File(System.getProperty("notes.repoRoot") ?: "../..", "api/task-reminder-input-cases.json").readText()).jsonObject
        val today = LocalDate.parse(doc["today"]!!.jsonPrimitive.content)
        val now = TaskReminders.parseTime(doc["now"]!!.jsonPrimitive.content)!!
        val places = doc["places"]!!.jsonArray.map { PlaceName(it.jsonObject["id"]!!.jsonPrimitive.content, it.jsonObject["name"]!!.jsonPrimitive.content) }
        for (c in doc["cases"]!!.jsonArray.map { it.jsonObject }) {
            val input = c["input"]!!.jsonPrimitive.content
            val parsed = TaskInput.parse(input, today, now = now, places = places)
            assertEquals(c["title"]!!.jsonPrimitive.content, parsed.title, "title of '$input'")
            assertEquals(c["dueDate"]!!.takeIf { it != JsonNull }?.jsonPrimitive?.content, parsed.dueDate?.toString(), "day of '$input'")
            assertEquals(c["priority"]?.jsonPrimitive?.int, parsed.priority, "priority of '$input'")
            assertEquals(c["recurrenceRule"]?.jsonPrimitive?.content, parsed.recurrence?.rule, "recurrence of '$input'")
            assertEquals(c["reminders"]!!, TaskReminders.toJson(parsed.reminders) ?: JsonArray(emptyList()), "reminders of '$input'")
            val spans = c["spans"]!!.jsonArray.map {
                val s = it.jsonObject
                Triple(s["start"]!!.jsonPrimitive.int, s["end"]!!.jsonPrimitive.int, s["kind"]!!.jsonPrimitive.content)
            }
            assertEquals(spans, parsed.spans.map { Triple(it.start, it.end, it.kind.name.lowercase()) }, "spans of '$input'")
        }
    }

    @Test
    fun without_places_and_now_a_time_is_today() {
        val parsed = TaskInput.parse("Bäcker um 8", LocalDate(2026, 12, 8))
        assertEquals(LocalDate(2026, 12, 8), parsed.dueDate)
        assertEquals(listOf<TaskReminder>(TaskReminder.Due(LocalTime(8, 0))), parsed.reminders)
    }

    @Test
    fun a_time_in_the_editors_title_is_on_the_tasks_day_and_adds_to_its_reminders() {
        val today = LocalDate(2026, 11, 20)
        val work = "019a9c00-0000-7000-8000-00000000f002"
        val places = listOf(PlaceName(work, "Arbeit"))
        val parsed = EditorTitle.recognise("Bericht um 9 Uhr abgeben wenn ich bei der Arbeit bin", "Bericht abgeben", today, LocalDate(2026, 11, 25), LocalTime(13, 0), places)
        assertNotNull(parsed)
        assertEquals(LocalDate(2026, 11, 25), parsed.dueDate)
        val edit = EditorTitle.merge(TaskEdit("x", null, null, LocalDate(2026, 11, 25), reminders = listOf(TaskReminder.Due(LocalTime(9, 0)))), parsed)
        assertEquals("Bericht abgeben", edit.title)
        assertEquals(listOf(TaskReminder.Due(LocalTime(9, 0)), TaskReminder.Place(work, TaskReminder.ARRIVE)), edit.reminders)
        assertEquals(true, edit.remindersChanged)
        // Words the title had before stay text.
        assertNull(EditorTitle.recognise("Bericht um 9 Uhr abgeben!", "Bericht um 9 Uhr abgeben", today, null, LocalTime(13, 0)))
        // A time already past on a task of today: tomorrow, as in the quick entry.
        assertEquals(LocalDate(2026, 11, 21), EditorTitle.recognise("Anrufen um 9 Uhr", "Anrufen", today, today, LocalTime(13, 0))!!.dueDate)
        // An overdue task: not on its past day, as in the quick entry instead.
        assertEquals(LocalDate(2026, 11, 20), EditorTitle.recognise("Anrufen um 18 Uhr", "Anrufen", today, LocalDate(2026, 11, 19), LocalTime(13, 0))!!.dueDate)
    }
}
