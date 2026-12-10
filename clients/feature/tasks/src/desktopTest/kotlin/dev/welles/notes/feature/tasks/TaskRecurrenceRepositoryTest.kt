package dev.welles.notes.feature.tasks

import dev.welles.notes.core.data.ContextHandler
import dev.welles.notes.core.data.LocalStore
import dev.welles.notes.core.data.RoomTransactionRunner
import dev.welles.notes.core.data.str
import dev.welles.notes.core.model.NotesJson
import dev.welles.notes.feature.tasks.data.TASK_TYPE
import dev.welles.notes.feature.tasks.data.TaskCheckOffs
import dev.welles.notes.feature.tasks.data.TaskEdit
import dev.welles.notes.feature.tasks.data.TaskHandler
import dev.welles.notes.feature.tasks.data.TaskRepository
import dev.welles.notes.feature.tasks.data.TasksContextKind
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Recurring tasks in the apps. Today is Monday 2026-12-07. */
class TaskRecurrenceRepositoryTest {
    private val clock = TestClock()
    private val db = testTasksDatabase()
    private val store = LocalStore(listOf(ContextHandler(db.contextDao(), TasksContextKind), TaskHandler(db.taskDao())), db.outboxDao(), RoomTransactionRunner(db), clock)
    private val repo = TaskRepository(db.taskDao(), store, clock)
    private val home = TasksContextKind.defaultId
    private val monday = LocalDate(2026, 12, 7)

    @AfterTest
    fun close() = db.close()

    private suspend fun pushed(id: String): JsonObject = NotesJson.decodeFromString(JsonObject.serializer(), db.outboxDao().get(TASK_TYPE, id)!!.payload)

    private suspend fun weekly(remaining: Int? = null) =
        repo.create(home, "Müll", dueDate = monday, recurrence = TaskRecurrence("FREQ=WEEKLY;BYDAY=MO", "due", monday, remaining))!!

    @Test
    fun the_quick_entry_creates_a_recurring_task_on_its_first_day() = runTest {
        val id = repo.capture(home, "Altpapier jeden ersten Donnerstag", monday)!!

        val task = repo.get(id)!!
        assertEquals(("Altpapier" to LocalDate(2027, 1, 7)), task.title to task.dueDate)
        assertEquals(TaskRecurrence("FREQ=MONTHLY;BYDAY=1TH", "due", LocalDate(2027, 1, 7), null, "jeden ersten Donnerstag"), task.recurrence)
        assertEquals("FREQ=MONTHLY;BYDAY=1TH", pushed(id)["recurrence"]!!.jsonObject.str("rule"))
    }

    @Test
    fun ticking_off_moves_a_recurring_task_on_and_keeps_it_open() = runTest {
        val id = weekly(remaining = 3)

        val tick = assertNotNull(repo.tick(id, monday))

        val task = repo.get(id)!!
        assertEquals(LocalDate(2026, 12, 14), tick.next)
        assertEquals(null to LocalDate(2026, 12, 14), task.completedAt to task.dueDate)
        assertEquals(clock.now.toString().take(19), task.lastDoneAt?.take(19))
        assertEquals(2, task.recurrence!!.remaining)
        assertNull(pushed(id)["completedAt"].takeIf { it != JsonNull })

        repo.undoTick(tick)
        val back = repo.get(id)!!
        assertEquals(Triple(monday, null, 3), Triple(back.dueDate, back.lastDoneAt, back.recurrence!!.remaining))
    }

    @Test
    fun the_last_time_finishes_it_with_last_done_equal_to_completed() = runTest {
        val id = weekly(remaining = 1)

        val tick = assertNotNull(repo.tick(id, monday))

        val data = pushed(id)
        assertNull(tick.next)
        assertNotNull(data.str("completedAt"))
        assertEquals(data.str("completedAt"), data.str("lastDoneAt"))
        repo.undoTick(tick)
        val back = repo.get(id)!!
        assertNull(back.completedAt)
        assertNull(back.lastDoneAt)
    }

    @Test
    fun finishing_and_skipping() = runTest {
        val id = weekly(remaining = 1)

        val skipped = assertNotNull(repo.skip(id, monday))
        assertEquals(LocalDate(2026, 12, 14), repo.get(id)!!.dueDate)
        assertEquals(1, repo.get(id)!!.recurrence!!.remaining) // skipping costs none of the times left
        assertNull(repo.get(id)!!.lastDoneAt)
        repo.undoTick(skipped)
        assertEquals(monday, repo.get(id)!!.dueDate)

        val finished = assertNotNull(repo.finish(id))
        val data = pushed(id)
        assertEquals(data.str("completedAt"), data.str("lastDoneAt"))
        repo.undoTick(finished)
        assertNull(repo.get(id)!!.completedAt)
    }

    @Test
    fun a_new_task_keeps_the_day_picked_after_its_recurrence() = runTest {
        val id = repo.create(home, "Gießen", dueDate = LocalDate(2026, 12, 8), recurrence = TaskRecurrence("FREQ=DAILY", "done", monday))!!

        assertEquals(LocalDate(2026, 12, 8), repo.get(id)!!.dueDate)
    }

    @Test
    fun a_rule_this_version_does_not_understand_is_finished_by_ticking_and_kept() = runTest {
        val id = repo.create(home, "Gießen", dueDate = monday, recurrence = TaskRecurrence("FREQ=DAILY;BYHOLIDAY=SKIP", "due", monday))!!

        repo.tick(id, monday)

        val task = repo.get(id)!!
        assertNotNull(task.completedAt)
        assertTrue(task.repeats)
        assertNull(task.recurrence!!.understood)
        assertEquals(RecurrenceLabel.UNKNOWN, task.recurrence!!.label())
    }

    @Test
    fun nie_in_the_editor_removes_a_rule_this_version_cannot_read() = runTest {
        val id = repo.create(home, "Gießen", dueDate = monday, recurrence = TaskRecurrence("FREQ=DAILY;BYHOLIDAY=SKIP", "due", monday))!!
        assertTrue(repo.get(id)!!.repeats)

        repo.update(id, TaskEdit("Gießen", null, null, monday, dueDateChanged = false, recurrence = null, recurrenceChanged = true))

        assertEquals(false, repo.get(id)!!.repeats)
    }

    @Test
    fun the_editor_sets_and_removes_a_recurrence_and_a_day_without_one_takes_it_along() = runTest {
        val id = repo.create(home, "Müll", dueDate = monday)!!
        val werktags = TaskRecurrence("FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR", "due", monday, null, "werktags")

        repo.update(id, TaskEdit("Müll", null, null, monday, dueDateChanged = false, recurrence = werktags, recurrenceChanged = true))
        assertEquals(werktags, repo.get(id)!!.recurrence)

        // Unchanged in the editor: stays.
        repo.update(id, TaskEdit("Müll", null, null, monday, dueDateChanged = false))
        assertEquals(werktags, repo.get(id)!!.recurrence)

        repo.update(id, TaskEdit("Müll", null, null, null, dueDateChanged = true))
        assertEquals(JsonNull, pushed(id)["recurrence"])
        assertNull(repo.get(id)!!.recurrence)
    }

    @Test
    fun check_offs_move_a_recurring_task_on_and_take_it_back() = runTest {
        val id = weekly()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val checkOffs = TaskCheckOffs(repo, TaskDates(clock) { TimeZone.UTC }, 300.milliseconds, scope)
        try {
            checkOffs.complete(id)
            assertEquals(LocalDate(2026, 12, 14), repo.get(id)!!.dueDate)
            assertTrue(id in checkOffs.lingering.value)

            checkOffs.undo(id)
            assertEquals(monday, repo.get(id)!!.dueDate)
            assertNull(repo.get(id)!!.lastDoneAt)

            checkOffs.complete(id)
            withContext(Dispatchers.Default) { delay(600) }
            assertTrue(id !in checkOffs.lingering.value)
            assertEquals(LocalDate(2026, 12, 14), repo.get(id)!!.dueDate)
        } finally {
            scope.cancel()
        }
    }
}

class TaskListLingeringTest {
    @Test
    fun under_today_a_task_ticked_a_moment_ago_stays_also_when_it_moved_to_a_later_day() {
        val today = LocalDate(2026, 12, 7)
        val moved = dev.welles.notes.feature.tasks.data.Task("a", "ctx", "Müll", null, null, 0.0, null, null, "2026-12-01T00:00:00Z", LocalDate(2026, 12, 14))
        val view = TaskView(todayOnly = true)

        assertEquals(emptyList(), TaskList.arrange(listOf(moved), view, today))
        assertEquals(listOf("a"), TaskList.arrange(listOf(moved), view, today, lingering = setOf("a")).flatMap { it.tasks }.map { it.id })
    }
}
