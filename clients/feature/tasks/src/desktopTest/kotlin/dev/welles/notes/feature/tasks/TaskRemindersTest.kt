package dev.welles.notes.feature.tasks

import dev.welles.notes.core.data.ContextHandler
import dev.welles.notes.core.data.LocalStore
import dev.welles.notes.core.data.RoomTransactionRunner
import dev.welles.notes.core.model.NotesJson
import dev.welles.notes.feature.tasks.data.PLACE_TYPE
import dev.welles.notes.feature.tasks.data.PlaceHandler
import dev.welles.notes.feature.tasks.data.PlaceRepository
import dev.welles.notes.feature.tasks.data.TASK_TYPE
import dev.welles.notes.feature.tasks.data.TaskEdit
import dev.welles.notes.feature.tasks.data.TaskHandler
import dev.welles.notes.feature.tasks.data.TaskRepository
import dev.welles.notes.feature.tasks.data.TasksContextKind
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** Reminders (same rules as the server's TaskReminders.cs) and places, in the model and the repositories. */
class TaskRemindersTest {
    private val place = "019a9c00-0000-7000-8000-00000000f001"

    private fun json(text: String) = NotesJson.parseToJsonElement(text)

    @Test
    fun reads_what_it_understands() {
        val reminders = TaskReminders.read(json("""
            [{"type":"at","at":"2026-12-14T15:00"},{"type":"due","time":"19:00"},{"type":"due","time":"18:00","daysBefore":1.0},
             {"type":"place","placeId":"$place","on":"arrive"},{"type":"weather","when":"rain"},{"type":"place","placeId":"$place","on":"near"},
             {"type":"at","at":"2026-12-14 15:00"},{"type":"due","time":"7:00"},{"type":"due","time":"07:00","daysBefore":-1},"x"]
        """))
        assertEquals(
            listOf(
                TaskReminder.At(LocalDateTime(2026, 12, 14, 15, 0)), TaskReminder.Due(LocalTime(19, 0)), TaskReminder.Due(LocalTime(18, 0), 1),
                TaskReminder.Place(place, TaskReminder.ARRIVE),
            ),
            reminders,
        )
        assertEquals(6, TaskReminders.unknown(json("""[{"type":"weather"},{"type":"due","time":"08:00"},1,2,3,4,5]""")))
        assertEquals(emptyList(), TaskReminders.read(null))
        assertEquals(listOf(TaskReminder.Due(LocalTime(8, 0))), TaskReminders.read(json("""[{"type":"due","time":"08:00","daysBefore":null}]""")))
    }

    @Test
    fun writing_keeps_unknown_entries_and_fields() {
        val before = json("""[{"type":"due","time":"08:00","x":1},{"type":"weather","when":"rain"},{"type":"at","at":"2098-12-31T15:00","sound":"chime"}]""")

        val written = TaskReminders.toJson(listOf(TaskReminder.At(LocalDateTime(2098, 12, 31, 15, 0)), TaskReminder.Due(LocalTime(9, 30), 2)), before)

        assertEquals(
            """[{"type":"weather","when":"rain"},{"type":"at","at":"2098-12-31T15:00","sound":"chime"},{"type":"due","time":"09:30","daysBefore":2}]""",
            NotesJson.encodeToString(JsonArray.serializer(), written!!),
        )
        assertNull(TaskReminders.toJson(emptyList(), json("""[{"type":"due","time":"08:00"}]""")))
    }

    @Test
    fun times_labels_and_past() {
        val today = LocalDate(2026, 12, 12)
        val due = TaskReminder.Due(LocalTime(18, 0), 1)
        assertEquals(LocalDateTime(2026, 12, 13, 18, 0), due.on(LocalDate(2026, 12, 14)))
        assertNull(due.on(null))
        assertNull(due.on(LocalDate(1, 1, 1)))
        assertEquals("Heute um 15:00", TaskReminders.label(TaskReminder.At(LocalDateTime(2026, 12, 12, 15, 0)), today))
        assertEquals("Morgen um 07:05", TaskReminders.label(TaskReminder.At(LocalDateTime(2026, 12, 13, 7, 5)), today))
        assertEquals("24.12. um 18:00", TaskReminders.label(TaskReminder.At(LocalDateTime(2026, 12, 24, 18, 0)), today))
        assertEquals("03.01.2027 um 09:00", TaskReminders.label(TaskReminder.At(LocalDateTime(2027, 1, 3, 9, 0)), today))
        assertEquals("Am Tag um 19:00", TaskReminders.label(TaskReminder.Due(LocalTime(19, 0)), today))
        assertEquals("1 Tag vorher um 18:00", TaskReminders.label(due, today))
        assertEquals("2 Tage vorher um 18:00", TaskReminders.label(TaskReminder.Due(LocalTime(18, 0), 2), today))
        assertEquals("Ankunft: Arbeit", TaskReminders.label(TaskReminder.Place(place, TaskReminder.ARRIVE), today) { "Arbeit" })
        assertEquals("Verlassen: Ort gelöscht", TaskReminders.label(TaskReminder.Place(place, TaskReminder.LEAVE), today))
        val now = LocalDateTime(2026, 12, 12, 10, 0)
        assertTrue(TaskReminders.isPast(TaskReminder.At(LocalDateTime(2026, 12, 12, 9, 59)), null, now))
        assertFalse(TaskReminders.isPast(TaskReminder.Due(LocalTime(9, 0)), null, now))
        assertFalse(TaskReminders.isPast(TaskReminder.Place(place, TaskReminder.ARRIVE), null, now))
    }

    private val db = testTasksDatabase()
    private val store = LocalStore(
        listOf(ContextHandler(db.contextDao(), TasksContextKind), TaskHandler(db.taskDao()), PlaceHandler(db.placeDao())),
        db.outboxDao(), RoomTransactionRunner(db), TestClock(),
    )
    private val tasks = TaskRepository(db.taskDao(), store, TestClock())
    private val places = PlaceRepository(db.placeDao(), store)

    @AfterTest
    fun close() = db.close()

    private suspend fun raw(id: String) = NotesJson.parseToJsonElement(db.taskDao().get(id)!!.rawData) as JsonObject

    @Test
    fun the_editor_writes_reminders_only_when_changed_and_keeps_unknown_ones() = runTest {
        val id = tasks.create(TasksContextKind.defaultId, "Zahnarzt", reminders = listOf(TaskReminder.Due(LocalTime(8, 0))))!!
        assertEquals(listOf(TaskReminder.Due(LocalTime(8, 0))), tasks.get(id)!!.reminders)
        // A newer version added one this version does not understand.
        store.change(TASK_TYPE, id, mapOf("reminders" to json("""[{"type":"due","time":"08:00"},{"type":"weather"}]""")))
        val task = tasks.get(id)!!
        assertEquals(1, task.remindersUnknown)

        tasks.update(id, TaskEdit("Zahnarzt", null, null, null, dueDateChanged = false, reminders = emptyList(), remindersChanged = false))
        assertEquals(json("""[{"type":"due","time":"08:00"},{"type":"weather"}]"""), raw(id)["reminders"])

        tasks.update(id, TaskEdit("Zahnarzt", null, null, null, dueDateChanged = false, reminders = listOf(TaskReminder.Place(place, TaskReminder.LEAVE)), remindersChanged = true))
        assertEquals(json("""[{"type":"weather"},{"type":"place","placeId":"$place","on":"leave"}]"""), raw(id)["reminders"])
    }

    @Test
    fun places_are_named_first_set_later_and_ordered() = runTest {
        val home = places.create("  Zuhause ")!!
        val work = places.create("Arbeit")!!
        assertNull(places.create("   "))
        places.setLocation(home, 52.5200081234, 13.40495, "Unter den Linden 1")
        places.setRadius(home, 20)
        places.rename(work, "Büro")
        places.reorder(listOf(work, home))

        val list = places.all().first()
        assertEquals(listOf("Büro", "Zuhause"), list.map { it.name })
        assertEquals(52.520008, list[1].latitude)
        assertEquals(50, list[1].radius)
        assertEquals("Unter den Linden 1", list[1].address)
        // A new position without an address: the old one no longer fits.
        places.setLocation(home, 52.0, 13.0)
        assertNull(places.list().single { it.id == home }.address)
        assertTrue(list[1].isSet)
        assertFalse(list[0].isSet)
        assertEquals(150, list[0].radiusOrDefault)

        places.delete(work)
        assertEquals(listOf("Zuhause"), places.list().map { it.name })
        places.restore(work)
        assertEquals(2, places.list().size)
        assertEquals(PLACE_TYPE, db.outboxDao().all().first().entityType)
    }
}
