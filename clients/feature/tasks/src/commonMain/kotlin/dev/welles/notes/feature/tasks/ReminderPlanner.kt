package dev.welles.notes.feature.tasks

import dev.welles.notes.feature.tasks.data.Task
import kotlin.time.Duration.Companion.hours
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/**
 * What the device has to do for time reminders (docs/task-reminders.md), decided from the open tasks alone: one check
 * shows everything that came due since the last one ([Plan.due], at most [CATCH_UP] back, e.g. while the device was
 * off) and says when to check next ([Plan.next]). Wall-clock times of this device, like the reminders themselves.
 */
object ReminderPlanner {
    /** How far back a check shows what it missed (device off, alarms delayed). */
    val CATCH_UP = 24.hours

    /** A task to show now, with the reminder that came (null: one snoozed with "Später"). */
    data class Due(val task: Task, val reminder: TaskReminder?)

    data class Plan(
        val due: List<Due>,
        /** The morning summary is due now. */
        val morning: Boolean,
        /** When to check next, null if nothing is coming. */
        val next: LocalDateTime?,
    )

    /**
     * [lastCheck]: when the previous check ran (null: never, then nothing is shown late). [morning]: the time of the
     * morning summary, null = off. [snoozed]: tasks put off with "Später", until when.
     */
    fun plan(
        open: List<Task>,
        lastCheck: LocalDateTime?,
        now: LocalDateTime,
        morning: LocalTime?,
        snoozed: Map<String, LocalDateTime> = emptyMap(),
        zone: TimeZone = TimeZone.currentSystemDefault(),
    ): Plan {
        val earliest = (now.toInstant(zone) - CATCH_UP).toLocalDateTime(zone)
        val from = lastCheck?.let { maxOf(it, earliest) } ?: now
        fun inWindow(t: LocalDateTime) = t > from && t <= now
        val due = mutableListOf<Due>()
        var next: LocalDateTime? = null
        fun later(t: LocalDateTime) { if (t > now && (next == null || t < next!!)) next = t }
        for (task in open) {
            if (task.completed) continue
            // The latest of several that came at once: one notification per task.
            var shown: TaskReminder? = null
            var shownAt: LocalDateTime? = null
            for (r in task.reminders) {
                val at = TaskReminders.time(r, task.dueDate) ?: continue
                if (inWindow(at) && (shownAt == null || at > shownAt)) { shown = r; shownAt = at }
                later(at)
            }
            val snooze = snoozed[task.id]
            if (shown != null) due += Due(task, shown)
            else if (snooze != null && inWindow(snooze)) due += Due(task, null)
            snooze?.let(::later)
        }
        var morningDue = false
        if (morning != null) {
            val today = now.date.atTime(morning)
            morningDue = inWindow(today)
            later(if (today > now) today else now.date.plus(DatePeriod(days = 1)).atTime(morning))
        }
        return Plan(due, morningDue, next)
    }

    /** Open tasks of the morning summary: planned for today or a past day, highest priority first, then in list order. */
    fun morningTasks(open: List<Task>, today: kotlinx.datetime.LocalDate): List<Task> = open
        .filter { !it.completed && it.dueDate != null && it.dueDate <= today }
        .sortedWith(compareBy<Task> { it.priority ?: 4 }.thenBy { it.position })
}
