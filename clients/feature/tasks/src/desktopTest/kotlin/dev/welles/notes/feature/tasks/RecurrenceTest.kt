package dev.welles.notes.feature.tasks

import dev.welles.notes.core.model.NotesJson
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Same cases as the server's RecurrenceTests (`api/recurrence-cases.json`): both must compute the same days and texts. */
class RecurrenceTest {
    private val doc = NotesJson.parseToJsonElement(File(System.getProperty("notes.repoRoot") ?: "../..", "api/recurrence-cases.json").readText()).jsonObject

    private fun cases(section: String) = doc[section]!!.jsonArray.map { it.jsonObject }
    private fun day(e: JsonElement?) = e?.takeIf { it != JsonNull }?.jsonPrimitive?.content?.let(LocalDate::parse)
    private fun recurrence(c: JsonObject) = TaskRecurrence(
        c["rule"]!!.jsonPrimitive.content, c["from"]!!.jsonPrimitive.content, day(c["start"])!!, c["remaining"]?.jsonPrimitive?.int,
    )

    @Test
    fun rules() {
        for (c in cases("rules")) {
            val rule = c["rule"]!!.jsonPrimitive.content
            assertEquals(c["wellFormed"]!!.jsonPrimitive.boolean, RecurrenceRule.isWellFormed(rule), "well-formed: '$rule'")
            assertEquals(c["normalized"]!!.takeIf { it != JsonNull }?.jsonPrimitive?.content, RecurrenceRule.parse(rule)?.toString(), "normalised: '$rule'")
        }
    }

    @Test
    fun next() {
        for (c in cases("next")) {
            assertEquals(day(c["next"]), recurrence(c).next(day(c["due"]), day(c["today"])!!), c["note"]!!.jsonPrimitive.content)
        }
    }

    @Test
    fun first() {
        for (c in cases("first")) assertEquals(day(c["first"]), recurrence(c).first(), "first of ${c["rule"]} from ${c["start"]}")
    }

    @Test
    fun labels() {
        for (c in cases("labels")) assertEquals(c["label"]!!.jsonPrimitive.content, recurrence(c).label(), "label of ${c["rule"]}")
    }

    @Test
    fun json_keeps_unknown_fields_and_reads_only_whole_numbers() {
        val o = NotesJson.parseToJsonElement("""{"rule":"FREQ=DAILY","from":"due","start":"2026-12-10","remaining":2,"later":true}""").jsonObject
        val r = assertNotNull(TaskRecurrence.fromJson(o))
        assertEquals(TaskRecurrence("FREQ=DAILY", "due", LocalDate(2026, 12, 10), 2), r)
        assertEquals(
            """{"rule":"FREQ=WEEKLY","from":"due","start":"2026-12-10","later":true}""",
            r.copy(remaining = null, rule = "FREQ=WEEKLY").toJson(o).toString(),
        )
        assertEquals(null, TaskRecurrence.fromJson(NotesJson.parseToJsonElement("""{"rule":"FREQ=DAILY","from":"due","start":"2026-12-10","remaining":5.0}""")))
    }

    @Test
    fun anEndDayIsSetAndRemovedKeepingTheRestOfTheRule() {
        val weekly = TaskRecurrence("FREQ=WEEKLY;BYDAY=MO", TaskRecurrence.FROM_DUE, LocalDate(2026, 11, 23), 3, "jeden Montag")

        val ending = weekly.withUntil(LocalDate(2026, 12, 31))
        assertEquals(weekly.copy(rule = "FREQ=WEEKLY;BYDAY=MO;UNTIL=20261231"), ending)
        assertEquals("Jeden Montag, bis 31.12.2026, noch 3×", ending.label())
        assertEquals(null, ending.next(LocalDate(2026, 12, 28), LocalDate(2026, 12, 28)))

        // The words named the end: they no longer fit.
        assertEquals(weekly.copy(input = null), ending.copy(input = "jeden Montag bis Jahresende").withUntil(null))

        // An end set here, changed or removed again: the words named none and stay.
        assertEquals(weekly, ending.withUntil(LocalDate(2027, 1, 31)).withUntil(null))

        val unknown = TaskRecurrence("FREQ=HOURLY", TaskRecurrence.FROM_DUE, LocalDate(2026, 11, 23))
        assertEquals(unknown, unknown.withUntil(LocalDate(2026, 12, 31)))
    }
}
