package dev.welles.notes.feature.tasks

import dev.welles.notes.core.model.NotesJson
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Same cases as the server's RecurrenceInputTests (`api/task-recurrence-input-cases.json`). */
class RecurrenceInputTest {
    @Test
    fun shared_cases_match_the_server() {
        val doc = NotesJson.parseToJsonElement(File(System.getProperty("notes.repoRoot") ?: "../..", "api/task-recurrence-input-cases.json").readText()).jsonObject
        val today = LocalDate.parse(doc["today"]!!.jsonPrimitive.content)
        for (c in doc["cases"]!!.jsonArray.map { it.jsonObject }) {
            val input = c["input"]!!.jsonPrimitive.content
            val parsed = TaskInput.parse(input, today)
            assertEquals(c["title"]!!.jsonPrimitive.content, parsed.title, "title of '$input'")
            assertEquals(c["priority"]!!.takeIf { it != JsonNull }?.jsonPrimitive?.int, parsed.priority, "priority of '$input'")
            assertEquals(c["dueDate"]!!.takeIf { it != JsonNull }?.jsonPrimitive?.content, parsed.dueDate?.toString(), "day of '$input'")
            val r = c["recurrence"] as? JsonObject
            if (r == null) {
                assertNull(parsed.recurrence, "recurrence of '$input'")
                continue
            }
            val text = r["text"]!!.jsonPrimitive.content
            val start = input.indexOf(text)
            assertEquals(TaskInput.Span(start, start + text.length, TaskInput.Kind.Recurrence), parsed.spans.single { it.kind == TaskInput.Kind.Recurrence }, "span of '$input'")
            assertEquals(
                TaskRecurrence(r["rule"]!!.jsonPrimitive.content, r["from"]!!.jsonPrimitive.content, LocalDate.parse(r["start"]!!.jsonPrimitive.content), r["remaining"]?.jsonPrimitive?.int, text),
                parsed.recurrence, "recurrence of '$input'",
            )
        }
    }

    /** Odd inputs never throw (as on the server): impossible days and numbers are just not a recurrence. */
    @Test
    fun odd_inputs_do_not_throw() {
        val odd = listOf(
            "jeden 31.2.", "jeden 0.", "jeden 99.", "alle 0 Tage putzen", "alle 999 Jahre feiern", "jeden Tag 0 mal", "jeden Tag 999 mal",
            "jeden Montag ab 31.2.", "jeden Montag bis gestern", "täglich bis 1.1.2020", "jeden 5. Montag im Februar", "jedes Jahr am 30.2.",
            "jeden 29. Februar Schaltjahr", "jeden jeden jeden Montag", "fest fest alle 2 Wochen", "alle zwölf Monate für 999 Jahre",
            "jeden Mo und und Fr", "montags, dienstags, und mittwochs", "Test täglich ab 1.6.9999 für 3 Jahre", "nächste Woche Tee täglich für 3 Tage", "", "   ",
        )
        for (input in odd) TaskInput.parse(input, LocalDate(2026, 12, 10)).recurrence?.let { assertNotNull(it.first(), input) }
    }
}
