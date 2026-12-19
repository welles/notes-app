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

    private fun plan(
        vararg tasks: Task,
        shown: Set<String>? = emptySet(),
        last: LocalDateTime? = LocalDateTime(2026, 12, 12, 9, 0),
        morning: LocalTime? = null,
        snoozed: Map<String, LocalDateTime> = emptyMap(),
    ) = ReminderPlanner.plan(tasks.toList(), shown, last, now, morning, snoozed, zone)

    @Test
    fun shows_what_has_not_been_shown_and_names_the_next() {
        val p = plan(
            task("a", TaskReminder.At(LocalDateTime(2026, 12, 12, 9, 30))),
            task("b", TaskReminder.At(LocalDateTime(2026, 12, 12, 9, 0))),
            task("c", TaskReminder.Due(LocalTime(10, 0)), due = LocalDate(2026, 12, 12)),
            task("d", TaskReminder.Due(LocalTime(18, 0), daysBefore = 1), due = LocalDate(2026, 12, 13)),
            task("e", TaskReminder.At(LocalDateTime(2026, 12, 12, 9, 45)), completed = true),
            task("f", TaskReminder.Due(LocalTime(9, 30))), // no day: rests
            task("g", TaskReminder.Place("019a9c00-0000-7000-8000-00000000f001", TaskReminder.ARRIVE)),
            shown = setOf(ReminderPlanner.key("b", LocalDateTime(2026, 12, 12, 9, 0))),
        )
        assertEquals(listOf("a", "c"), p.due.map { it.task.id })
        assertEquals(LocalDateTime(2026, 12, 12, 18, 0), p.next)
        assertFalse(p.morning)
        assertEquals(setOf("a|2026-12-12T09:30", "b|2026-12-12T09:00", "c|2026-12-12T10:00"), p.shown)
        // Shown once: the next check does not show them again.
        assertTrue(ReminderPlanner.plan(listOf(task("a", TaskReminder.At(LocalDateTime(2026, 12, 12, 9, 30)))), p.shown, now, now, null, zone = zone).due.isEmpty())
    }

    @Test
    fun a_reminder_that_arrives_late_by_sync_still_comes_within_a_day() {
        // The check at 10:00 has run already; the task comes with a sync afterwards.
        val late = task("a", TaskReminder.At(LocalDateTime(2026, 12, 12, 9, 0)))
        assertEquals(listOf("a"), plan(late, last = now).due.map { it.task.id })
        val old = task("b", TaskReminder.At(LocalDateTime(2026, 12, 11, 9, 59)))
        assertTrue(plan(old).due.isEmpty())
    }

    @Test
    fun a_task_moved_to_yesterday_by_the_server_does_not_remind_again() {
        // Due Monday 7.12., reminded then; the server moved it to yesterday (Fri 11.12.) overnight. Last check: 9:00 today.
        val moved = task("a", TaskReminder.Due(LocalTime(18, 0)), due = LocalDate(2026, 12, 11))
        assertTrue(plan(moved).due.isEmpty())
        // Also when no check ran after its time yesterday (the move then gives it a new, unshown time).
        assertTrue(plan(moved, last = LocalDateTime(2026, 12, 11, 8, 0)).due.isEmpty())
        // One before the day of a task due today does come (its day is not past).
        val before = task("b", TaskReminder.Due(LocalTime(20, 0), daysBefore = 1), due = LocalDate(2026, 12, 12))
        assertEquals(listOf("b"), plan(before, last = LocalDateTime(2026, 12, 11, 8, 0)).due.map { it.task.id })
    }

    @Test
    fun shown_keys_outlive_a_completed_task_within_the_window() {
        val key = ReminderPlanner.key("a", LocalDateTime(2026, 12, 12, 9, 0))
        val old = ReminderPlanner.key("b", LocalDateTime(2026, 12, 10, 9, 0))
        val p = plan(shown = setOf(key, old))
        assertEquals(setOf(key), p.shown)
        // Reopened: not shown a second time.
        assertTrue(plan(task("a", TaskReminder.At(LocalDateTime(2026, 12, 12, 9, 0))), shown = p.shown).due.isEmpty())
    }

    @Test
    fun one_notification_per_task_with_the_latest_reminder() {
        val p = plan(task("a", TaskReminder.At(LocalDateTime(2026, 12, 12, 9, 10)), TaskReminder.At(LocalDateTime(2026, 12, 12, 9, 50))))
        assertEquals(listOf(TaskReminder.At(LocalDateTime(2026, 12, 12, 9, 50))), p.due.map { it.reminder })
    }

    @Test
    fun the_first_check_shows_nothing_old_but_remembers_it() {
        val old = task("a", TaskReminder.At(LocalDateTime(2026, 12, 12, 9, 30)))
        val first = plan(old, shown = null, last = null, morning = LocalTime(8, 0))
        assertTrue(first.due.isEmpty())
        assertFalse(first.morning)
        assertEquals(setOf("a|2026-12-12T09:30"), first.shown)
    }

    @Test
    fun morning_summary_once_a_day_and_snoozes() {
        val m = plan(last = LocalDateTime(2026, 12, 12, 7, 59), morning = LocalTime(8, 0))
        assertTrue(m.morning)
        assertEquals(LocalDateTime(2026, 12, 13, 8, 0), m.next)
        assertFalse(plan(last = LocalDateTime(2026, 12, 12, 8, 0), morning = LocalTime(8, 0)).morning)
        assertEquals(LocalDateTime(2026, 12, 12, 11, 0), plan(morning = LocalTime(11, 0)).next)

        val snoozed = plan(task("a"), task("b"), snoozed = mapOf("a" to LocalDateTime(2026, 12, 12, 9, 55), "b" to LocalDateTime(2026, 12, 12, 10, 30)))
        assertEquals(listOf("a"), snoozed.due.map { it.task.id })
        assertNull(snoozed.due.single().reminder)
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

    private fun inContext(t: Task, context: String) = t.copy(contextId = context)

    @Test
    fun only_the_active_context_reminds_and_the_others_count_as_shown() {
        val work = inContext(task("w", TaskReminder.At(LocalDateTime(2026, 12, 12, 9, 30))), "work")
        val home = inContext(task("h", TaskReminder.At(LocalDateTime(2026, 12, 12, 9, 45))), "home")
        val later = inContext(task("l", TaskReminder.At(LocalDateTime(2026, 12, 12, 11, 0))), "work")
        val p = ReminderPlanner.plan(listOf(work, home, later), emptySet(), LocalDateTime(2026, 12, 12, 9, 0), now, null, zone = zone, context = "home")
        assertEquals(listOf("h"), p.due.map { it.task.id })
        // Switching to "work" afterwards does not bring up what came while on "home".
        assertEquals(setOf("w|2026-12-12T09:30", "h|2026-12-12T09:45"), p.shown)
        assertTrue(ReminderPlanner.plan(listOf(work, home), p.shown, now, now, null, zone = zone, context = "work").due.isEmpty())
        // The next check follows the other contexts too (harmless, and nothing to redo after a switch).
        assertEquals(LocalDateTime(2026, 12, 12, 11, 0), p.next)
    }

    @Test
    fun a_snooze_of_another_context_waits_for_it() {
        val work = inContext(task("w"), "work")
        val home = inContext(task("h"), "home")
        val snoozed = mapOf("w" to LocalDateTime(2026, 12, 12, 9, 30), "h" to LocalDateTime(2026, 12, 12, 9, 45), "gone" to LocalDateTime(2026, 12, 12, 11, 0))
        val p = ReminderPlanner.plan(listOf(work, home), emptySet(), now, now, null, snoozed, zone, context = "home")
        assertEquals(listOf("h"), p.due.map { it.task.id })
        assertNull(p.due.single().reminder)
        assertEquals(setOf("h", "gone"), p.snoozesUsed)
        // Back on "work": it comes then.
        val back = ReminderPlanner.plan(listOf(work, home), p.shown, now, now, null, snoozed - p.snoozesUsed, zone, context = "work")
        assertEquals(listOf("w"), back.due.map { it.task.id })
        assertEquals(setOf("w"), back.snoozesUsed)
    }

    @Test
    fun the_morning_summary_lists_the_active_context_only() {
        val today = LocalDate(2026, 12, 12)
        val list = ReminderPlanner.morningTasks(
            listOf(inContext(task("w", due = today), "work"), inContext(task("h", due = today), "home")),
            today,
            "home",
        )
        assertEquals(listOf("h"), list.map { it.id })
    }

    @Test
    fun a_waiting_snooze_of_another_context_runs_out_after_a_day() {
        val work = inContext(task("w"), "work")
        // Put off on Friday, back on "work" on Monday: not caught up, like any reminder older than a day.
        val snoozed = mapOf("w" to LocalDateTime(2026, 12, 9, 15, 0))
        val p = ReminderPlanner.plan(listOf(work), emptySet(), now, now, null, snoozed, zone, context = "work")
        assertTrue(p.due.isEmpty())
        assertEquals(setOf("w"), p.snoozesUsed)
        assertEquals(setOf("w"), ReminderPlanner.plan(listOf(work), emptySet(), now, now, null, snoozed, zone, context = "home").snoozesUsed)
    }
}
