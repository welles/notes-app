package dev.welles.notes.feature.tasks

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.welles.notes.core.data.ContextHandler
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.LocalRecord
import dev.welles.notes.core.data.LocalStore
import dev.welles.notes.core.data.RoomTransactionRunner
import dev.welles.notes.core.data.jsonOf
import dev.welles.notes.core.data.str
import dev.welles.notes.core.model.NotesJson
import dev.welles.notes.feature.tasks.data.TASK_TYPE
import dev.welles.notes.feature.tasks.data.TaskCheckOffs
import dev.welles.notes.feature.tasks.data.TaskEdit
import dev.welles.notes.feature.tasks.data.TaskHandler
import dev.welles.notes.feature.tasks.data.TaskRepository
import dev.welles.notes.feature.tasks.data.TasksContextKind
import dev.welles.notes.feature.tasks.data.TasksDatabase
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The apps' database, in memory. */
fun testTasksDatabase(): TasksDatabase = Room.inMemoryDatabaseBuilder<TasksDatabase>()
    .setDriver(BundledSQLiteDriver())
    .setQueryCoroutineContext(Dispatchers.IO)
    .build()

internal class TestClock(var now: Instant = Instant.parse("2026-12-07T10:00:00Z")) : Clock {
    override fun now() = now
}

class TaskRepositoryTest {
    private val clock = TestClock()
    private val db = testTasksDatabase()
    private val tasks = TaskHandler(db.taskDao())
    private val store = LocalStore(listOf(ContextHandler(db.contextDao(), TasksContextKind), tasks), db.outboxDao(), RoomTransactionRunner(db), clock)
    private val repo = TaskRepository(db.taskDao(), store, clock)
    private val contexts = ContextRepository(db.contextDao(), db.localSettingsDao(), store, TasksContextKind)
    private val home = TasksContextKind.defaultId

    @AfterTest
    fun close() = db.close()

    private suspend fun pushed(id: String): JsonObject =
        NotesJson.decodeFromString(JsonObject.serializer(), db.outboxDao().get(TASK_TYPE, id)!!.payload)

    private suspend fun titles(contextId: String = home) = TaskList.sorted(repo.open(contextId).first(), TaskSort.Manual).map { it.title }

    @Test
    fun create_writes_the_full_entity_on_top() = runTest {
        val first = repo.create(home, "  Zahnarzt   anrufen ")!!
        clock.now += 1000.milliseconds
        repo.create(home, "Steuer", priority = 1, description = "**bis Juli**")!!
        assertNull(repo.create(home, "   "))

        assertEquals(listOf("Steuer", "Zahnarzt anrufen"), titles())
        val data = pushed(first)
        assertEquals("Zahnarzt anrufen", data.str("title"))
        assertEquals(home, data.str("contextId"))
        for (key in listOf("description", "priority", "completedAt", "icon")) assertEquals(JsonNull, data[key], key)
        assertTrue(data["position"] is JsonPrimitive)
        assertEquals(1, repo.open(home).first().single { it.title == "Steuer" }.priority)
    }

    @Test
    fun a_new_title_clears_the_icon_other_edits_keep_it() = runTest {
        val id = repo.create(home, "Milch")!!
        // The server drew an icon.
        tasks.put(LocalRecord(id, 3, false, tasks.get(id)!!.data.let { JsonObject(it + ("icon" to JsonPrimitive("<svg/>"))) }))
        db.outboxDao().delete(TASK_TYPE, id)

        repo.update(id, TaskEdit("Milch", "fettarm", 2, null))
        assertEquals("<svg/>", repo.get(id)!!.icon)
        assertEquals(JsonPrimitive("<svg/>"), pushed(id)["icon"])

        repo.update(id, TaskEdit("Hafermilch", "fettarm", 2, null))
        assertNull(repo.get(id)!!.icon)
        assertEquals(JsonNull, pushed(id)["icon"])
        assertEquals("Hafermilch", repo.get(id)!!.title)
        assertEquals(2, repo.get(id)!!.priority)
        assertEquals("fettarm", repo.get(id)!!.description)

        // A blank title keeps the old one; an empty description becomes null.
        repo.update(id, TaskEdit(" ", "", null, null))
        assertEquals("Hafermilch", repo.get(id)!!.title)
        assertNull(repo.get(id)!!.description)
        assertNull(repo.get(id)!!.priority)
    }

    @Test
    fun redraw_clears_the_icon() = runTest {
        val id = repo.create(home, "Milch")!!
        tasks.put(LocalRecord(id, 3, false, JsonObject(tasks.get(id)!!.data + ("icon" to JsonPrimitive("<svg/>")))))
        repo.redrawIcon(id)
        assertNull(repo.get(id)!!.icon)
        assertEquals(JsonNull, pushed(id)["icon"])
    }

    @Test
    fun ticking_lingers_a_second_and_can_be_taken_back() = runTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val checkOffs = TaskCheckOffs(repo, TaskDates(clock), 300.milliseconds, scope)
            var settled = 0
            checkOffs.onSettled = { settled++ }
            val milk = repo.create(home, "Milch")!!
            val bread = repo.create(home, "Brot")!!

            checkOffs.toggle(milk)
            assertEquals(setOf(milk), checkOffs.lingering.value)
            // Completed right away (survives the process), but still shown in place.
            assertNotNull(repo.get(milk)!!.completedAt)
            assertEquals(setOf("Milch", "Brot"), repo.visible(home, checkOffs.lingering.value).first().map { it.title }.toSet())

            checkOffs.toggle(milk) // taken back
            assertNull(repo.get(milk)!!.completedAt)
            assertTrue(checkOffs.lingering.value.isEmpty())

            checkOffs.toggle(bread)
            withContext(Dispatchers.Default) { delay(800) }
            assertTrue(checkOffs.lingering.value.isEmpty())
            assertEquals(1, settled)
            assertNotNull(repo.get(bread)!!.completedAt)
            assertEquals(listOf("Milch"), repo.visible(home, checkOffs.lingering.value).first().map { it.title })
            assertFalse(checkOffs.undo(bread))
            // A tap on a task that already left does nothing.
            checkOffs.toggle(bread)
            assertTrue(checkOffs.lingering.value.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun done_list_newest_first_and_restore() = runTest {
        val a = repo.create(home, "A")!!
        val b = repo.create(home, "B")!!
        repo.setCompleted(a, true)
        clock.now += 1000.milliseconds
        repo.setCompleted(b, true)
        assertEquals(listOf("B", "A"), repo.done(home).first().map { it.title })
        assertTrue(repo.open(home).first().isEmpty())

        repo.setCompleted(a, false)
        assertEquals(JsonNull, pushed(a)["completedAt"])
        assertEquals(listOf("A"), titles())
        assertEquals(listOf("B"), repo.done(home).first().map { it.title })

        // Deleted from the done list, then brought back.
        repo.delete(b)
        assertTrue(repo.done(home).first().isEmpty())
        repo.restore(b)
        assertEquals(listOf("B"), repo.done(home).first().map { it.title })
    }

    @Test
    fun reorder_places_between_neighbours_and_renormalises() = runTest {
        val c = repo.create(home, "C")!!
        val b = repo.create(home, "B")!!
        val a = repo.create(home, "A")!!
        assertEquals(listOf("A", "B", "C"), titles())

        repo.place(a, after = b, before = c)
        assertEquals(listOf("B", "A", "C"), titles())
        val pa = repo.get(a)!!.position
        assertTrue(repo.get(b)!!.position < pa && pa < repo.get(c)!!.position)

        repo.place(c, after = null, before = b)
        assertEquals(listOf("C", "B", "A"), titles())
        repo.place(c, after = a, before = null)
        assertEquals(listOf("B", "A", "C"), titles())

        // Squeeze until the gap is too small: all positions are renumbered, the order stays.
        repeat(60) { i -> if (i % 2 == 0) repo.place(c, after = b, before = a) else repo.place(a, after = b, before = c) }
        val order = titles()
        val positions = repo.openTasks(home).map { it.position }
        assertEquals(positions.sorted(), positions)
        assertEquals(positions.size, positions.toSet().size)
        assertEquals(3, order.size)
    }

    @Test
    fun move_to_another_context() = runTest {
        contexts.ensureDefaultContext()
        val work = contexts.create("Arbeit")
        val id = repo.create(home, "Bericht")!!
        repo.moveToContext(id, work)
        assertEquals(work, repo.get(id)!!.contextId)
        assertTrue(repo.open(home).first().isEmpty())
        assertEquals(listOf("Bericht"), repo.open(work).first().map { it.title })
        assertEquals(work, pushed(id).str("contextId"))
        // The context counts it (so it cannot be deleted while not empty).
        assertEquals(1, contexts.countIn(work))
        assertFalse(contexts.delete(work))
    }

    @Test
    fun unknown_fields_and_priorities_survive_an_edit() = runTest {
        val id = "019a8f00-0000-7000-8000-00000000f001"
        store.applyRemote(
            dev.welles.notes.core.model.SyncEnvelope(
                TASK_TYPE, id, 4, false,
                jsonOf(
                    "id" to id, "createdAt" to "2026-12-01T10:00:00.000Z", "modifiedAt" to "2026-12-01T10:00:00.000Z", "deletedAt" to null,
                    "version" to 4, "contextId" to home, "title" to "Neu", "description" to null, "priority" to 4, "position" to 1.0,
                    "completedAt" to null, "icon" to null, "dueAt" to "2026-12-24",
                ),
            ),
        )
        assertNull(repo.get(id)!!.priority)
        repo.update(id, TaskEdit("Neuer", null, null, null))
        val data = pushed(id)
        assertEquals("2026-12-24", data.str("dueAt"))
        // Not touched: the newer version's priority stays.
        assertEquals(JsonPrimitive(4), data["priority"])
    }

    @Test
    fun a_planned_day_is_written_read_and_cleared() = runTest {
        val id = repo.create(home, "Steuer", dueDate = kotlinx.datetime.LocalDate(2026, 12, 24))!!
        assertEquals(kotlinx.datetime.LocalDate(2026, 12, 24), repo.get(id)!!.dueDate)
        assertEquals(JsonPrimitive("2026-12-24"), pushed(id)["dueDate"])

        // Left as it is: nothing written, even if the editor saw another day.
        db.outboxDao().delete(TASK_TYPE, id)
        repo.update(id, TaskEdit("Steuer", null, null, kotlinx.datetime.LocalDate(2026, 12, 25), dueDateChanged = false))
        assertEquals(kotlinx.datetime.LocalDate(2026, 12, 24), repo.get(id)!!.dueDate)
        assertNull(db.outboxDao().get(TASK_TYPE, id))

        repo.update(id, TaskEdit("Steuer", null, null, null))
        assertNull(repo.get(id)!!.dueDate)
        assertEquals(JsonNull, pushed(id)["dueDate"])

        // A malformed day from elsewhere reads as none, and stays as it came in the kept JSON.
        tasks.put(LocalRecord(id, 9, false, JsonObject(tasks.get(id)!!.data + ("dueDate" to JsonPrimitive("bald")))))
        assertNull(repo.get(id)!!.dueDate)
        assertEquals(JsonPrimitive("bald"), tasks.get(id)!!.data["dueDate"])
    }

    @Test
    fun the_quick_entry_keeps_the_input_for_the_ai_until_the_user_decides() = runTest {
        val today = kotlinx.datetime.LocalDate(2026, 12, 8)
        val id = repo.capture(home, " P1 Heute Email an Chef schreibn ", today)!!
        val task = repo.get(id)!!
        assertEquals(Triple("Email an Chef schreibn", 1, today), Triple(task.title, task.priority, task.dueDate))
        assertEquals("P1 Heute Email an Chef schreibn", task.input)
        assertTrue(task.inputPending)
        assertEquals(JsonPrimitive(true), pushed(id)["inputPending"])

        // The AI's reading arrives; an editor opened before leaves the fields it did not touch.
        tasks.put(LocalRecord(id, 5, false, JsonObject(tasks.get(id)!!.data + mapOf(
            "title" to JsonPrimitive("Email an Chef schreiben"), "inputPending" to JsonPrimitive(false),
        ))))
        db.outboxDao().delete(TASK_TYPE, id)
        repo.update(id, TaskEdit("Email an Chef schreibn", "Bis Mittag", 1, today, dueDateChanged = false, titleChanged = false, priorityChanged = false))
        assertEquals("Email an Chef schreiben", repo.get(id)!!.title)
        assertEquals(JsonPrimitive("Email an Chef schreiben"), pushed(id)["title"])

        // Changed by the user before the AI: no longer pending.
        val other = repo.capture(home, "morgen Stuer", today)!!
        repo.update(other, TaskEdit("Steuer", null, null, null, dueDateChanged = false))
        assertFalse(repo.get(other)!!.inputPending)
        assertEquals(JsonPrimitive(false), pushed(other)["inputPending"])
    }

    @Test
    fun a_task_made_otherwise_has_no_input() = runTest {
        val id = repo.create(home, "Steuer")!!
        assertNull(repo.get(id)!!.input)
        assertFalse(repo.get(id)!!.inputPending)
        assertFalse("input" in pushed(id))
    }
}
