package dev.welles.notes.feature.tasks

import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.todayIn

/**
 * The planned day of a task (`dueDate`, `yyyy-MM-dd`), on this device's calendar. A past day counts as today: it
 * is shown and filtered as today's (the server keeps open tasks of past days at yesterday).
 */
class TaskDates(private val clock: Clock = Clock.System, private val zone: () -> TimeZone = { TimeZone.currentSystemDefault() }) {
    val today: LocalDate get() = clock.todayIn(zone())
    val tomorrow: LocalDate get() = today.plus(DatePeriod(days = 1))

    /** Today, again whenever a new day starts (checked every minute: also after the clock or zone changed). */
    val todays: Flow<LocalDate> = flow {
        while (true) {
            emit(today)
            delay(1.minutes)
        }
    }.distinctUntilChanged()

    /** The day a task is shown for. */
    fun effective(due: LocalDate?): LocalDate? = due?.let { maxOf(it, today) }

    /** Planned for today (or a past day). */
    fun isDue(due: LocalDate?): Boolean = due != null && due <= today

    /** "Heute", "Morgen", a weekday within the next week, else the date ("24.12.", another year "03.01.2028"). */
    fun label(due: LocalDate): String {
        val today = today
        val day = maxOf(due, today)
        val days = day.toEpochDays() - today.toEpochDays()
        return when {
            days == 0L -> "Heute"
            days == 1L -> "Morgen"
            days < 7 -> WEEKDAYS.getValue(day.dayOfWeek)
            day.year == today.year -> "${two(day.day)}.${two(day.month.ordinal + 1)}."
            else -> "${two(day.day)}.${two(day.month.ordinal + 1)}.${day.year}"
        }
    }

    companion object {
        private val WEEKDAYS = mapOf(
            DayOfWeek.MONDAY to "Montag", DayOfWeek.TUESDAY to "Dienstag", DayOfWeek.WEDNESDAY to "Mittwoch",
            DayOfWeek.THURSDAY to "Donnerstag", DayOfWeek.FRIDAY to "Freitag", DayOfWeek.SATURDAY to "Samstag", DayOfWeek.SUNDAY to "Sonntag",
        )

        private fun two(n: Int) = n.toString().padStart(2, '0')

        /** `yyyy-MM-dd`, null for anything else. */
        fun parse(text: String?): LocalDate? = text?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    }
}
