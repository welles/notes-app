package dev.welles.notes.feature.tasks

import dev.welles.notes.feature.tasks.data.Task
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

class TaskDatesTest {
    // Friday, 2026-11-20, 23:30 UTC = 00:30 on Saturday in Berlin.
    private val clock = object : Clock {
        override fun now() = Instant.parse("2026-11-20T23:30:00Z")
    }
    private val berlin = TaskDates(clock) { TimeZone.of("Europe/Berlin") }
    private val utc = TaskDates(clock) { TimeZone.UTC }

    @Test
    fun today_is_the_local_day() {
        assertEquals(LocalDate(2026, 11, 21), berlin.today)
        assertEquals(LocalDate(2026, 11, 20), utc.today)
        assertEquals(LocalDate(2026, 11, 22), berlin.tomorrow)
    }

    @Test
    fun labels_read_like_a_calendar_and_past_days_are_today() {
        val today = utc.today
        assertEquals("Heute", utc.label(LocalDate(2026, 11, 17)))
        assertEquals("Heute", utc.label(today))
        assertEquals("Morgen", utc.label(LocalDate(2026, 11, 21)))
        assertEquals("Sonntag", utc.label(LocalDate(2026, 11, 22)))
        assertEquals("Donnerstag", utc.label(LocalDate(2026, 11, 26)))
        assertEquals("27.11.", utc.label(LocalDate(2026, 11, 27)))
        assertEquals("04.01.2027", utc.label(LocalDate(2027, 1, 4)))
        assertEquals(today, utc.effective(LocalDate(2026, 1, 1)))
        assertEquals(null, utc.effective(null))
    }

    @Test
    fun parses_only_plain_days() {
        assertEquals(LocalDate(2026, 12, 24), TaskDates.parse("2026-12-24"))
        assertEquals(null, TaskDates.parse("24.12.2026"))
        assertEquals(null, TaskDates.parse("2026-12-24T10:00:00Z"))
        assertEquals(null, TaskDates.parse(null))
    }

    @Test
    fun today_view_shows_today_and_past_days_only() {
        fun task(id: String, due: LocalDate?) = Task(id, "ctx", id, null, null, 0.0, null, null, "2026-11-0${id.last()}T10:00:00.000Z", due)
        val tasks = listOf(task("t1", LocalDate(2026, 11, 19)), task("t2", LocalDate(2026, 11, 20)), task("t3", LocalDate(2026, 11, 21)), task("t4", null))

        val shown = TaskList.arrange(tasks, TaskView(todayOnly = true), LocalDate(2026, 11, 20)).flatMap { it.tasks }.map { it.id }
        val all = TaskList.arrange(tasks, TaskView(), LocalDate(2026, 11, 20)).flatMap { it.tasks }.map { it.id }

        assertEquals(listOf("t1", "t2"), shown.sorted())
        assertEquals(4, all.size)
        assertEquals(emptyList(), TaskList.arrange(listOf(task("t4", null)), TaskView(todayOnly = true), LocalDate(2026, 11, 20)))
    }
}
