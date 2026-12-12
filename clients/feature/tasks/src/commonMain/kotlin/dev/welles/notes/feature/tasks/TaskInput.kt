package dev.welles.notes.feature.tasks

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.plus

/**
 * Quick entry of a task in one line ("P1 Heute Email an Chef schreiben"): a priority (P1–P3) and the first day word
 * (heute, morgen, übermorgen, a weekday, "nächste Woche", "in 3 Tagen", "am 24.12.") are taken out of the title.
 * Works offline; the server's AI looks at the original input once more (typos, what this misses). Same rules and
 * cases as the server's `TaskInput` (`api/task-input-cases.json`).
 */
object TaskInput {
    enum class Kind { Priority, Date, Recurrence, Time, Place }

    /** [start, end) in the input. */
    data class Span(val start: Int, val end: Int, val kind: Kind)

    /** What the input says; [recurrence] anchored on its first day, which is then [dueDate]. */
    /** [reminders]: a time ("um 15 Uhr", on the task's day) and a place reminder ("wenn ich zuhause bin"), as recognised. */
    data class Parsed(
        val title: String, val priority: Int?, val dueDate: LocalDate?, val spans: List<Span>, val recurrence: TaskRecurrence? = null,
        val reminders: List<TaskReminder> = emptyList(),
    )

    /** A day expression ("4.1.", "Montag", "morgen") starting right at an index, and where it ends. */
    data class DayMatch(val day: LocalDate, val end: Int)

    fun dayAt(input: String, index: Int, today: LocalDate): DayMatch? {
        if (index > input.length) return null
        val m = datePattern.matchAt(input, index) ?: return null
        return day(m, today)?.let { DayMatch(it, m.range.last + 1) }
    }

    private const val B = "(?<![\\p{L}\\p{N}])"
    private const val E = "(?![\\p{L}\\p{N}])"
    private val priorityPattern = Regex("${B}[pP]([1-3])$E")
    private val weekdays = listOf("montag", "dienstag", "mittwoch", "donnerstag", "freitag", "samstag", "sonntag")
    private val datePattern = Regex(
        B + "(?:" +
            "(?<rel>übermorgen|morgen|heute)" +
            "|(?:(?:am|nächsten|kommenden|diesen)[ \\t\\u00A0]+)?(?<wd>${weekdays.joinToString("|")})" +
            "|(?:nächste|nächster|kommende)[ \\t\\u00A0]+woche" +
            "|in[ \\t\\u00A0]+(?<n>[0-9]{1,3}|einem|einer|zwei|drei)[ \\t\\u00A0]+(?<unit>tagen|tag|wochen|woche)" +
            "|(?:am[ \\t\\u00A0]+)?(?<d>[0-9]{1,2})\\.(?<m>[0-9]{1,2})\\.(?<y>[0-9]{4}|[0-9]{2})?" +
            ")" + "(?![\\p{L}\\p{N}])",
        RegexOption.IGNORE_CASE,
    )
    private val separators = " ,;:-–".toSet()
    private val SPACES = Regex("[ \\t\\u00A0]+")
    private val SPACE_BEFORE_SEPARATOR = Regex("[ \\t\\u00A0]+([,;:])")

    /**
     * What [input] says. With [previous] (the title before an edit) only what is new counts: a day, priority or recurrence
     * the previous title had too (the same words, case and spacing aside) stays part of the title, so fixing a typo in
     * "Guten Morgen sagen" does not make it a task for tomorrow.
     */
    fun parse(input: String, today: LocalDate, previous: String? = null, now: LocalTime? = null, places: List<PlaceName> = emptyList()): Parsed {
        val known = previous?.let { recognizable(it, today, places) }
        val r = recognize(input, today, known, now, places)
        val spans = r.spans
        val title = clean(buildString {
            var at = 0
            for (s in spans) { append(input, at, s.start); append(' '); at = s.end }
            append(input, at, input.length)
        })
        // Nothing recognised, or only a day or a priority: the input is the title then, as typed.
        if (spans.isEmpty() || title.isEmpty()) return Parsed(input.replace(SPACES, " ").trim(), null, null, emptyList())
        return Parsed(title, r.priority, r.due, spans, r.recurrence, r.reminders)
    }

    private class Recognized(val spans: List<Span>, val priority: Int?, val due: LocalDate?, val recurrence: TaskRecurrence?, val reminders: List<TaskReminder>)

    /** A recognised part by its kind and words, to find it again in an edited title. */
    private fun key(input: String, s: Span) = "${s.kind}:${input.substring(s.start, s.end).replace(SPACES, " ").lowercase()}"

    /** A day by its words without a lead-in: "Montag" and "am Montag" are the same, "nächste Woche" is not. */
    private fun dayKey(m: MatchResult) = "Day:" + m.value.replace(SPACES, " ").lowercase().replace(LEAD_IN, "")
    private val LEAD_IN = Regex("^(?:am|nächsten|kommenden|diesen) ")

    /** Keys of everything that could be recognised in [input], not only the first of each kind. */
    private fun recognizable(input: String, today: LocalDate, places: List<PlaceName>): Set<String> = buildSet {
        for (p in priorityPattern.findAll(input)) add(key(input, Span(p.range.first, p.range.last + 1, Kind.Priority)))
        val marked = mutableListOf<IntRange>()
        while (true) {
            val p = ReminderInput.findPlace(input, places, marked) ?: break
            add(key(input, Span(p.start, p.end, Kind.Place)))
            marked += p.start until p.end
        }
        while (true) {
            val t = ReminderInput.findTime(input, marked) ?: break
            add(key(input, Span(t.start, t.end, Kind.Time)))
            marked += t.start until t.end
        }
        val taken = mutableListOf<IntRange>()
        while (true) {
            val found = RecurrenceInput.find(input, today, taken) ?: break
            add(key(input, Span(found.start, found.end, Kind.Recurrence)))
            taken += found.start until found.end
        }
        for (m in datePattern.findAll(input)) if (day(m, today) != null) add(dayKey(m))
    }

    /** Spans sorted by start; parts whose [key] is in [known] stay text. */
    private fun recognize(input: String, today: LocalDate, known: Set<String>?, now: LocalTime?, places: List<PlaceName>): Recognized {
        val spans = mutableListOf<Span>()
        // Parts the previous title had too: they stay in the title, and nothing inside them counts.
        val kept = mutableListOf<IntRange>()
        fun old(s: Span) = known != null && key(input, s) in known
        fun overlaps(start: Int, end: Int) = spans.any { start < it.end && it.start < end } || kept.any { start < it.last + 1 && it.first < end }
        var priority: Int? = null
        for (p in priorityPattern.findAll(input)) {
            val span = Span(p.range.first, p.range.last + 1, Kind.Priority)
            if (old(span)) { kept += span.start until span.end; continue }
            priority = p.groupValues[1].toInt()
            spans += span
            break
        }
        // A place ("wenn ich zuhause bin") and a time ("um 15 Uhr") before days and recurrences: their words are no day.
        // One the previous title had too stays text; the search goes on after it.
        val reminders = mutableListOf<TaskReminder>()
        while (true) {
            val place = ReminderInput.findPlace(input, places, spans.map { it.start until it.end } + kept) ?: break
            val span = Span(place.start, place.end, Kind.Place)
            if (old(span)) { kept += span.start until span.end; continue }
            spans += span
            reminders += place.reminder
            break
        }
        var at: LocalTime? = null
        while (true) {
            val time = ReminderInput.findTime(input, spans.map { it.start until it.end } + kept) ?: break
            val span = Span(time.start, time.end, Kind.Time)
            if (old(span)) { kept += span.start until span.end; continue }
            spans += span
            at = (time.reminder as TaskReminder.Due).time
            break
        }
        // A recurrence ("jeden Montag") before a single day, whose words it may contain.
        // One the previous title had too stays text; the search goes on after it.
        var found: RecurrenceInput.Found? = null
        while (true) {
            val next = RecurrenceInput.find(input, today, spans.map { it.start until it.end } + kept) ?: break
            val span = Span(next.start, next.end, Kind.Recurrence)
            if (!old(span)) { found = next; spans += span; break }
            kept += span.start until span.end
        }
        var due: LocalDate? = null
        for (m in datePattern.findAll(input)) {
            if (overlaps(m.range.first, m.range.last + 1)) continue
            val day = day(m, today) ?: continue
            val span = Span(m.range.first, m.range.last + 1, Kind.Date)
            if (known != null && dayKey(m) in known) continue
            due = day
            spans += span
            break
        }
        var recurrence = found?.recurrence
        if (recurrence != null) {
            // A day of its own ("morgen jeden Montag") is where it starts, unless it says so itself ("ab …"), and only if it
            // still has a day from there ("übermorgen … täglich bis morgen" keeps its own).
            due?.let { d -> found!!.startingOn(d)?.let { recurrence = it } }
            due = recurrence!!.start
        }
        // A time is a reminder on the task's day; without a day it is today, or tomorrow once that time has passed.
        at?.let { t ->
            if (due == null) due = if (now != null && t <= now) today.plus(DatePeriod(days = 1)) else today
            reminders.add(0, TaskReminder.Due(t))
        }
        spans.sortBy { it.start }
        return Recognized(spans, priority, due, recurrence, reminders)
    }

    private fun clean(text: String): String {
        val words = text.split(SPACES).filter { it.isNotEmpty() }
        // A separator left behind by a removed word ("Rechnung zahlen, morgen").
        return words.joinToString(" ").trim { it in separators }.replace(SPACE_BEFORE_SEPARATOR, "$1").trim { it in separators }
    }

    private fun day(m: MatchResult, today: LocalDate): LocalDate? {
        val g = m.groups
        val text = m.value.lowercase()
        g["rel"]?.let {
            return when (it.value.lowercase()) {
                "heute" -> today
                "morgen" -> today.plus(DatePeriod(days = 1))
                else -> today.plus(DatePeriod(days = 2))
            }
        }
        g["wd"]?.let {
            val target = weekdays.indexOf(it.value.lowercase()) + 1
            val ahead = (target - today.dayOfWeek.isoDayNumber + 7) % 7
            return today.plus(DatePeriod(days = if (ahead == 0) 7 else ahead))
        }
        if (text.endsWith("woche") && !text.startsWith("in")) {
            return today.plus(DatePeriod(days = 8 - today.dayOfWeek.isoDayNumber))
        }
        g["unit"]?.let { unit ->
            val n = when (val v = g["n"]!!.value.lowercase()) {
                "einem", "einer" -> 1
                "zwei" -> 2
                "drei" -> 3
                else -> v.toInt()
            }
            val days = if (unit.value.lowercase().startsWith("woche")) n * 7 else n
            return today.plus(DatePeriod(days = days))
        }
        val d = g["d"]?.value?.toInt() ?: return null
        val mo = g["m"]!!.value.toInt()
        // Two digits are this century's ("24.12.27"), four are the year itself.
        val y = g["y"]?.value?.let { if (it.length == 2) 2000 + it.toInt() else it.toInt() }
        val year = y ?: today.year
        if (year < 1) return null // as the server: no year 0
        val date = runCatching { LocalDate(year, mo, d) }.getOrNull() ?: return null
        return if (y == null && date < today) runCatching { LocalDate(year + 1, mo, d) }.getOrNull() else date
    }
}
