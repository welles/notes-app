package dev.welles.notes.feature.tasks

import dev.welles.notes.feature.tasks.data.Task
import kotlin.time.Duration.Companion.hours
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/**
 * What the device has to do for time reminders (docs/task-reminders.md), decided from the open tasks alone: one check
 * shows every reminder of the last [CATCH_UP] that has not been shown yet ([Plan.due]; also one that arrived late by
 * sync, or while the device was off) and says when to check next ([Plan.next]). Wall-clock times of this device, like
 * the reminders themselves.
 */
object ReminderPlanner {
    /** How far back a check shows what it has not shown yet. */
    val CATCH_UP = 24.hours

    /** A task to show now, with the reminder that came (null: one snoozed with "Später"). */
    data class Due(val task: Task, val reminder: TaskReminder?)

    data class Plan(
        val due: List<Due>,
        /** The morning summary is due now. */
        val morning: Boolean,
        /** When to check next, null if nothing is coming. */
        val next: LocalDateTime?,
        /** What counts as shown after this check ([key]s within [CATCH_UP]): pass it to the next one. */
        val shown: Set<String>,
        /** Snoozes that are used up (shown now, or the task is done or gone): forget them. */
        val snoozesUsed: Set<String> = emptySet(),
    )

    /** A reminder of a task at a time, as remembered between checks. */
    fun key(taskId: String, at: LocalDateTime) = "$taskId|${TaskReminders.formatAt(at)}"

    /**
     * [shown]: keys of reminders already shown; null on the very first check, which takes everything past as shown (a
     * new install does not bring up old reminders). [lastCheck]: when the previous check ran, for the morning summary
     * (once a day, not caught up). [morning]: its time, null = off. [snoozed]: tasks put off with "Später", until when.
     * [context]: only tasks of this context (the active one of the device) come; null = all. Reminders of the others
     * count as shown all the same, so switching contexts does not bring up a day of missed ones; their snoozes wait (for [CATCH_UP], like everything else).
     */
    fun plan(
        open: List<Task>,
        shown: Set<String>?,
        lastCheck: LocalDateTime?,
        now: LocalDateTime,
        morning: LocalTime?,
        snoozed: Map<String, LocalDateTime> = emptyMap(),
        zone: TimeZone = TimeZone.currentSystemDefault(),
        context: String? = null,
    ): Plan {
        val earliest = (now.toInstant(zone) - CATCH_UP).toLocalDateTime(zone)
        val due = mutableListOf<Due>()
        val nowShown = mutableSetOf<String>()
        var next: LocalDateTime? = null
        fun later(t: LocalDateTime) { if (t > now && (next == null || t < next!!)) next = t }
        fun mine(task: Task) = context == null || task.contextId == context
        for (task in open) {
            if (task.completed) continue
            // The latest of several that came at once: one notification per task.
            var latest: TaskReminder? = null
            var latestAt: LocalDateTime? = null
            for (r in task.reminders) {
                val at = TaskReminders.time(r, task.dueDate) ?: continue
                later(at)
                if (at > now || at <= earliest) continue
                // A task of a past day: the server moves it to yesterday every night, which gives a reminder on its day a
                // new time each night. Such a reminder only comes while the day is today or later (one of yesterday that
                // was missed while the device was off is not caught up).
                if (r is TaskReminder.Due && task.dueDate != null && task.dueDate < now.date) continue
                val key = key(task.id, at)
                nowShown += key
                if (shown == null || key in shown) continue
                if (latestAt == null || at > latestAt) { latest = r; latestAt = at }
            }
            val snooze = snoozed[task.id]
            if (!mine(task)) { snooze?.let(::later); continue }
            if (latest != null) due += Due(task, latest)
            else if (snooze != null && snooze <= now && snooze > earliest) due += Due(task, null)
            snooze?.let(::later)
        }
        var morningDue = false
        if (morning != null) {
            val today = now.date.atTime(morning)
            morningDue = lastCheck != null && today > maxOf(lastCheck, earliest) && today <= now
            later(if (today > now) today else now.date.plus(DatePeriod(days = 1)).atTime(morning))
        }
        // Kept for the window as well: a task completed and reopened, or the clock set back, does not bring them again.
        shown?.filterTo(nowShown) { k -> k.substringAfter('|').let(TaskReminders::parseAt)?.let { it > earliest } == true }
        val snoozesUsed = snoozed.filter { (id, until) -> open.firstOrNull { it.id == id }?.let { it.completed || until <= earliest || (until <= now && mine(it)) } ?: true }.keys
        return Plan(due, morningDue, next, nowShown, snoozesUsed)
    }

    /** Open tasks of the morning summary: planned for today or a past day, highest priority first, then in list order. */
    fun morningTasks(open: List<Task>, today: LocalDate, context: String? = null): List<Task> = open
        .filter { (context == null || it.contextId == context) && !it.completed && it.dueDate != null && it.dueDate <= today }
        .sortedWith(compareBy<Task> { it.priority ?: 4 }.thenBy { it.position })
}
