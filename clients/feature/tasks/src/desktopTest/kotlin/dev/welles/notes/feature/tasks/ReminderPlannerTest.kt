package dev.welles.notes.feature.tasks

import dev.welles.notes.feature.tasks.data.Task
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone

class ReminderPlannerTest {
    private val zone = TimeZone.of("Europe/Berlin")
    private val now = LocalDateTime(2026, 12, 12, 10, 0)

    private fun task(id: String, vararg reminders: TaskReminder, due: LocalDate? = null, priority: Int? = null, position: Double = 0.0, completed: Boolean = false) =
        Task(id, "ctx", "Aufgabe $id", null, priority, position, if (completed) "2026-12-12T08:00:00.000Z" else null, null, "2026-12-01T00:00:00.000Z",
            dueDate = due, reminders = reminders.toList())

    private fun plan(vararg tasks: Task, last: LocalDateTime? = LocalDateTime(2026, 12, 12, 9, 0), morning: LocalTime? = null, snoozed: Map<String, LocalDateTime> = emptyMap()) =
        ReminderPlanner.plan(tasks.toList(), last, now, morning, snoozed, zone)

    @Test
    fun shows_what_came_since_the_last_check_and_names_the_next() {
        val p = plan(
            task("a", TaskReminder.At(LocalDateTime(2026, 12, 12, 9, 30))),
            task("b", TaskReminder.At(LocalDateTime(2026, 12, 12, 9, 0))), // exactly at the last check: shown then
            task("c", TaskReminder.Due(LocalTime(10, 0)), due = LocalDate(2026, 12, 12)),
            task("d", TaskReminder.Due(LocalTime(18, 0), daysBefore = 1), due = LocalDate(2026, 12, 13)),
            task("e", TaskReminder.At(LocalDateTime(2026, 12, 12, 9, 45)), completed = true),
            task("f", TaskReminder.Due(LocalTime(9, 30))), // no day: rests
            task("g", TaskReminder.Place("019a9c00-0000-7000-8000-00000000f001", TaskReminder.ARRIVE)),
        )
        assertEquals(listOf("a", "c"), p.due.map { it.task.id })
        assertEquals(LocalDateTime(2026, 12, 12, 18, 0), p.next)
        assertFalse(p.morning)
    }

    @Test
    fun one_notification_per_task_with_the_latest_reminder() {
        val p = plan(task("a", TaskReminder.At(LocalDateTime(2026, 12, 12, 9, 10)), TaskReminder.At(LocalDateTime(2026, 12, 12, 9, 50))))
        assertEquals(listOf(TaskReminder.At(LocalDateTime(2026, 12, 12, 9, 50))), p.due.map { it.reminder })
    }

    @Test
    fun a_first_check_shows_nothing_old_and_catch_up_is_limited_to_a_day() {
        val old = task("a", TaskReminder.At(LocalDateTime(2026, 12, 12, 9, 30)))
        assertTrue(plan(old, last = null).due.isEmpty())
        val days = task("b", TaskReminder.At(LocalDateTime(2026, 12, 10, 12, 0)), TaskReminder.At(LocalDateTime(2026, 12, 11, 12, 0)))
        assertEquals(listOf(TaskReminder.At(LocalDateTime(2026, 12, 11, 12, 0))), plan(days, last = LocalDateTime(2026, 12, 1, 0, 0)).due.map { it.reminder })
    }

    @Test
    fun morning_summary_once_a_day_and_snoozes() {
        val m = plan(last = LocalDateTime(2026, 12, 12, 7, 59), morning = LocalTime(8, 0))
        assertTrue(m.morning)
        assertEquals(LocalDateTime(2026, 12, 13, 8, 0), m.next)
        assertFalse(plan(last = LocalDateTime(2026, 12, 12, 8, 0), morning = LocalTime(8, 0)).morning)
        assertEquals(LocalDateTime(2026, 12, 12, 11, 0), plan(morning = LocalTime(11, 0)).next)

        val snoozed = plan(task("a"), task("b"), snoozed = mapOf("a" to LocalDateTime(2026, 12, 12, 9, 55), "b" to LocalDateTime(2026, 12, 12, 10, 30)))
        assertEquals(listOf(ReminderPlanner.Due(snoozed.due.single().task, null)), snoozed.due)
        assertEquals("a", snoozed.due.single().task.id)
        assertEquals(LocalDateTime(2026, 12, 12, 10, 30), snoozed.next)
        assertNull(plan().next)
    }

    @Test
    fun the_morning_summary_lists_todays_and_overdue_tasks_by_priority() {
        val today = LocalDate(2026, 12, 12)
        val list = ReminderPlanner.morningTasks(
            listOf(
                task("late", due = LocalDate(2026, 12, 1), position = 2.0),
                task("p1", due = today, priority = 1, position = 5.0),
                task("tomorrow", due = LocalDate(2026, 12, 13)),
                task("none"),
                task("first", due = today, position = 1.0),
                task("done", due = today, completed = true),
            ),
            today,
        )
        assertEquals(listOf("p1", "first", "late"), list.map { it.id })
    }
}
