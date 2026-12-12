package dev.welles.notes.feature.tasks

import dev.welles.notes.core.model.NotesJson
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class TaskInputTest {
    /** Same cases as the server's TaskInputTests – both must recognise the same. */
    @Test
    fun shared_cases_match_the_server() {
        val doc = NotesJson.parseToJsonElement(
            File(System.getProperty("notes.repoRoot") ?: "../..", "api/task-input-cases.json").readText(),
        ).jsonObject
        val today = LocalDate.parse(doc["today"]!!.jsonPrimitive.content)
        for (c in doc["cases"]!!.jsonArray.map { it.jsonObject }) {
            val input = c["input"]!!.jsonPrimitive.content
            val parsed = TaskInput.parse(input, today, c["previous"]?.jsonPrimitive?.content)
            assertEquals(c["title"]!!.jsonPrimitive.content, parsed.title, "title of '$input'")
            assertEquals(c["priority"]!!.takeIf { it != JsonNull }?.jsonPrimitive?.int, parsed.priority, "priority of '$input'")
            assertEquals(c["dueDate"]!!.takeIf { it != JsonNull }?.jsonPrimitive?.content, parsed.dueDate?.toString(), "day of '$input'")
            val spans = c["spans"]!!.jsonArray.map { s ->
                val o = s.jsonObject
                TaskInput.Span(o["start"]!!.jsonPrimitive.int, o["end"]!!.jsonPrimitive.int,
                    when (o["kind"]!!.jsonPrimitive.content) { "priority" -> TaskInput.Kind.Priority; "recurrence" -> TaskInput.Kind.Recurrence; else -> TaskInput.Kind.Date })
            }
            assertEquals(spans, parsed.spans, "spans of '$input'")
        }
    }
}
