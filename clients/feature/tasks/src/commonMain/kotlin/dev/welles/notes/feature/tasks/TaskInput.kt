package dev.welles.notes.feature.tasks

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.plus

/**
 * Quick entry of a task in one line ("P1 Heute Email an Chef schreiben"): a priority (P1–P3) and the first day word
 * (heute, morgen, übermorgen, a weekday, "nächste Woche", "in 3 Tagen", "am 24.12.") are taken out of the title.
 * Works offline; the server's AI looks at the original input once more (typos, what this misses). Same rules and
 * cases as the server's `TaskInput` (`api/task-input-cases.json`).
 */
object TaskInput {
    enum class Kind { Priority, Date }

    /** [start, end) in the input. */
    data class Span(val start: Int, val end: Int, val kind: Kind)

    data class Parsed(val title: String, val priority: Int?, val dueDate: LocalDate?, val spans: List<Span>)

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

    fun parse(input: String, today: LocalDate): Parsed {
        val spans = mutableListOf<Span>()
        var priority: Int? = null
        priorityPattern.find(input)?.let {
            priority = it.groupValues[1].toInt()
            spans += Span(it.range.first, it.range.last + 1, Kind.Priority)
        }
        var due: LocalDate? = null
        for (m in datePattern.findAll(input)) {
            if (spans.any { s -> m.range.first < s.end && s.start <= m.range.last }) continue
            val day = day(m, today) ?: continue
            due = day
            spans += Span(m.range.first, m.range.last + 1, Kind.Date)
            break
        }
        spans.sortBy { it.start }
        val title = clean(buildString {
            var at = 0
            for (s in spans) { append(input, at, s.start); append(' '); at = s.end }
            append(input, at, input.length)
        })
        // Nothing recognised, or only a day or a priority: the input is the title then, as typed.
        if (spans.isEmpty() || title.isEmpty()) return Parsed(input.replace(SPACES, " ").trim(), null, null, emptyList())
        return Parsed(title, priority, due, spans)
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
