package dev.welles.notes.feature.tasks

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.plus

/**
 * Recognises a recurrence in the quick entry ("jeden ersten Donnerstag", "alle 2 Wochen montags ab 4.1.", "werktags
 * bis 31.3."), see the rule list in `docs/recurring-tasks.md`. Used by [TaskInput]; same patterns as the server's
 * `RecurrenceInput` (cases in `api/task-recurrence-input-cases.json`). Only ASCII digits and spaces (also no-break ones).
 */
object RecurrenceInput {
    /**
     * What was found: [start, end) in the input; the recurrence anchored on its first day; whether it had its own start
     * ("ab …", then a day elsewhere in the input is not its start).
     */
    class Found internal constructor(val start: Int, val end: Int, val recurrence: TaskRecurrence, val ownStart: Boolean, private val rebuild: (LocalDate) -> TaskRecurrence?) {
        /**
         * The same recurrence beginning on [day] (a day of its own elsewhere in the input, the task's day in the editor):
         * "für 3 Wochen" counts from there. Null if it has no day from there; also null with its own start ("ab …").
         */
        fun startingOn(day: LocalDate): TaskRecurrence? = if (ownStart) null else rebuild(day)
    }

    private const val S = "[ \\t\\u00A0]+"
    private const val BEFORE = "(?<![\\p{L}\\p{N}])"
    private const val AFTER = "(?![\\p{L}\\p{N}])"
    private const val AND = "(?:[ \\t\\u00A0]*,[ \\t\\u00A0]*|[ \\t\\u00A0]+und[ \\t\\u00A0]+)"

    private const val NUM = "(?:[0-9]{1,3}|zwei|drei|vier|fünf|sechs|sieben|acht|neun|zehn|elf|zwölf)"
    private const val EVERY = "(?:zweiten|dritten|vierten|fünften|anderen|[0-9]{1,2}\\.)"
    /** A weekday; short forms only capitalised ("Mo", not the word "so"). */
    private const val LONG = "(?:montag|dienstag|mittwoch|donnerstag|freitag|samstag|sonntag)"
    private const val SHORT = "(?-i:Mo|Di|Mi|Do|Fr|Sa|So)"
    private const val DAY = "(?:$LONG|$SHORT)"
    /** A list of all long or all short weekdays: "Montag und Donnerstag", "Mo, Mi und Fr" (not "Montag und so"). */
    private const val DAYS = "(?:$LONG(?:$AND$LONG)*|$SHORT(?:$AND$SHORT)*)"
    private const val ADVERB = "(?:montags|dienstags|mittwochs|donnerstags|freitags|samstags|sonntags)"
    private const val ADVERBS = "$ADVERB(?:$AND$ADVERB)*"
    private const val PLACE = "(?:ersten|zweiten|dritten|vierten|fünften|letzten|vorletzten|[1-5]\\.)"
    private const val MONTH = "(?:januar|februar|märz|april|mai|juni|juli|august|september|oktober|november|dezember)"
    /** Days of the month: "15.", "1. und 15." (not a date "24.12.", not "2. Montag"). */
    private const val MONTH_DAYS = "[0-9]{1,2}\\.(?![0-9])(?:$AND[0-9]{1,2}\\.(?![0-9]))*(?!$S(?:$DAY|werktag|$MONTH)$AFTER)"
    private const val DATE = "[0-9]{1,2}\\.(?:[0-9]{1,2}\\.(?![0-9])|$S$MONTH$AFTER)"
    private const val OF_MONTH = "(?:$S(?:im|des|jeden|jedes|eines)${S}monats?)"
    private const val IN_MONTH = "(?:${S}im$S(?<mon>$MONTH))"

    private enum class Shape { Daily, Workdays, Weekend, Weekly, Weekdays, Monthly, MonthDays, MonthEdge, PlaceDays, PlaceWorkday, Yearly, YearDate, Quarter }

    private fun r(pattern: String) = Regex("$BEFORE(?:$pattern)$AFTER", RegexOption.IGNORE_CASE)

    /** In this order: of two found at the same place, the longer wins, then the earlier here. */
    private val patterns: List<Pair<Shape, Regex>> = listOf(
        Shape.Daily to r("täglich|jeden${S}tag|alle$S(?<n>$NUM)${S}tage|jeden$S(?<o>$EVERY)${S}tag"),
        Shape.Workdays to r("werktags|(?:jeden|an${S}jedem)${S}werktag|an${S}werktagen|montags${S}bis${S}freitags|(?:jeden$S)?mo[ \\t\\u00A0]*[-–][ \\t\\u00A0]*fr"),
        Shape.Weekend to r("(?:jedes|an${S}jedem)${S}wochenende"),
        Shape.Weekly to r(
            "(?:wöchentlich|jede${S}woche|alle$S(?<n>$NUM)${S}wochen|jede$S(?<o>zweite|dritte|vierte|andere)${S}woche|(?<w>zwei|drei|vier)wöchentlich|(?:14|vierzehn)-?tägig)" +
                "(?:$S(?:am$S(?<days>$DAYS)|(?<adv>$ADVERBS)))?",
        ),
        Shape.Weekdays to r("jeden$S(?:(?<o>zweiten|dritten|vierten|anderen)$S)?(?<days>$DAYS)|(?:immer$S)?(?<adv>$ADVERBS)"),
        Shape.Monthly to r(
            "(?:monatlich|jeden${S}monat|alle$S(?<n>$NUM)${S}monate|jeden$S(?<o>zweiten|dritten|anderen)${S}monat|(?<w>zwei|drei)monatlich|(?<q>vierteljährlich|quartalsweise)|(?<h>halbjährlich))" +
                "(?:${S}am$S(?:(?<md>$MONTH_DAYS)|(?<last>letzten(?:${S}tag)?|monatsende|monatsletzten)|(?<places>$PLACE(?:$AND$PLACE)*$S$DAY)))?",
        ),
        Shape.MonthDays to r("jeden$S(?<md>$MONTH_DAYS)$OF_MONTH?|am$S(?<md2>$MONTH_DAYS)$OF_MONTH"),
        Shape.MonthEdge to r(
            "(?:jeden|jedes|zu${S}jedem|an${S}jedem)$S(?:(?<first>monatsanfang|monatsersten|monatsbeginn)|(?<last>monatsende|monatsletzten|ultimo))" +
                "|jeden$S(?<edge>letzten|vorletzten)${S}tag(?:${S}im${S}monat|${S}des${S}monats)?",
        ),
        Shape.PlaceDays to r("jeden$S(?<places>$PLACE(?:$AND$PLACE)*$S$DAY(?:$AND$PLACE$S$DAY)*)(?:$IN_MONTH|$OF_MONTH)?"),
        Shape.PlaceWorkday to r("jeden$S(?<place>$PLACE)${S}werktag(?:$IN_MONTH|$OF_MONTH)?"),
        Shape.Yearly to r("(?:jährlich|jedes${S}jahr|alle$S(?<n>$NUM)${S}jahre|jedes$S(?<o>zweite|dritte|andere)${S}jahr)(?:${S}am$S(?<date>$DATE))?"),
        Shape.YearDate to r("jeden$S(?<date>$DATE)"),
        Shape.Quarter to r("(?:jeden|jedes|zu${S}jedem|an${S}jedem)$S(?:(?<first>quartalsanfang|quartalsbeginn)|(?<last>quartalsende))"),
    )

    private val fixed = Regex("${BEFORE}fest$S\\z", RegexOption.IGNORE_CASE)
    private const val LEAD = "[ \\t\\u00A0]*,?[ \\t\\u00A0]*"
    private val fromDone = Regex(
        "$LEAD(?:nach$S(?:der$S)?erledigung|nach${S}dem$S(?:abhaken|erledigen)|ab${S}erledigung|seit${S}dem${S}letzten${S}mal)$AFTER", RegexOption.IGNORE_CASE,
    )
    private val fromOrUntil = Regex("$LEAD(?<word>ab|bis)$S", RegexOption.IGNORE_CASE)
    private val times = Regex("$LEAD(?<n>[0-9]{1,3})[ \\t\\u00A0]*(?:mal|×|x)$AFTER", RegexOption.IGNORE_CASE)
    private val untilLead = Regex("(?:(?:zum|einschließlich|inklusive|inkl\\.)$S)?", RegexOption.IGNORE_CASE)
    private const val YEAR = "[1-9][0-9]{3}"
    private const val NEXT_ONE = "(?:nächsten|nächster|kommenden|kommender)"
    /** The end of a period after "bis": "Ende des Jahres", "Monatsende", "Ende März", "15. März 2027", "Silvester". */
    private val untilEnd = Regex(
        "(?:" +
            "(?<year>jahresende|ende$S(?:des|dieses)${S}jahres|ende$S(?:des$S)?(?<ny>$NEXT_ONE)${S}jahres|ende$S(?<y1>$YEAR))" +
            "|(?<month>monatsende|ende$S(?:des|dieses)${S}monats|ende$S(?:des$S)?(?<nm>$NEXT_ONE)${S}monats)" +
            "|(?<quarter>quartalsende|ende$S(?:des|dieses)${S}quartals)" +
            "|(?<week>ende$S(?:der|dieser)${S}woche|ende$S(?:der$S)?(?<nw>$NEXT_ONE)${S}woche)" +
            "|ende$S(?<mon1>$MONTH)(?:$S(?<y2>$YEAR))?" +
            "|(?<d>[0-9]{1,2})\\.$S(?<mon2>$MONTH)(?:$S(?<y3>$YEAR))?" +
            "|(?<eve>silvester|heiligabend)" +
            ")$AFTER",
        RegexOption.IGNORE_CASE,
    )
    private val forSpan = Regex("${LEAD}für$S(?:(?<n>$NUM)$S(?<unit>tage|wochen|monate|jahre)|(?:einen|eine)$S(?<unit1>tag|woche|monat|jahr))$AFTER", RegexOption.IGNORE_CASE)

    private val codes = listOf("mo", "di", "mi", "do", "fr", "sa", "so")
    private val rfc = listOf("MO", "TU", "WE", "TH", "FR", "SA", "SU")
    private val months = listOf("januar", "februar", "märz", "april", "mai", "juni", "juli", "august", "september", "oktober", "november", "dezember")
    private const val WORKDAYS = "MO,TU,WE,TH,FR"
    private val andRegex = Regex(AND, RegexOption.IGNORE_CASE)
    private val placeRegex = Regex("^$PLACE$", RegexOption.IGNORE_CASE)

    /** A named group, or null when it did not take part or the pattern has none of that name. */
    private fun MatchResult.g(name: String): MatchGroup? = try { groups[name] } catch (_: IllegalArgumentException) { null }

    private fun MatchResult.length() = range.last - range.first + 1

    /** The first recurrence in [input] that does not overlap [taken], or null. */
    fun find(input: String, today: LocalDate, taken: List<IntRange> = emptyList()): Found? {
        var best: MatchResult? = null
        var shape = Shape.Daily
        for ((s, pattern) in patterns) {
            val m = pattern.findAll(input).firstOrNull { m -> taken.none { m.range.first < it.last + 1 && it.first < m.range.last + 1 } } ?: continue
            val b = best
            if (b == null || m.range.first < b.range.first || m.range.first == b.range.first && m.length() > b.length()) {
                best = m
                shape = s
            }
        }
        val match = best ?: return null
        val rule = rule(shape, match) ?: return null

        var start = match.range.first
        var end = match.range.last + 1
        var done: Boolean? = null
        fixed.find(input.substring(0, start))?.let {
            done = false
            start = it.range.first
        }
        var from: LocalDate? = null
        var until: LocalDate? = null
        var count: Int? = null
        var untilIndex: Int? = null
        var span: Pair<String, Int>? = null
        var more = true
        while (more) {
            more = false
            val d = fromDone.matchAt(input, end)
            if (d != null) {
                done = true
                end += d.length()
                more = true
                continue
            }
            val t = times.matchAt(input, end)
            val n = t?.g("n")?.value?.toInt()
            if (t != null && count == null && n != null && n > 0) {
                count = n
                end += t.length()
                more = true
                continue
            }
            val f = forSpan.matchAt(input, end)
            if (f != null && span == null && until == null) {
                val unit = (f.g("unit") ?: f.g("unit1"))!!.value.lowercase()
                span = unit to (f.g("n")?.let { number(it.value) } ?: 1)
                end += f.length()
                more = true
                continue
            }
            val w = fromOrUntil.matchAt(input, end)
            val isFrom = w?.g("word")?.value.equals("ab", ignoreCase = true)
            val day = w?.let { if (isFrom) TaskInput.dayAt(input, end + it.length(), today) else untilAt(input, end + it.length(), today, from) }
            if (w != null && day != null) {
                when {
                    isFrom && from == null -> from = day.day
                    !isFrom && until == null && span == null -> { until = day.day; untilIndex = end + w.length() }
                    else -> break
                }
                end = day.end
                more = true
            }
        }

        // An end of a period counts from the own start, also when "ab …" came after it.
        untilIndex?.let { ui -> from?.let { f -> until = untilAt(input, ui, today, f)?.day ?: until } }

        val text = input.substring(start, end).trim()
        val forDone = done
        val ownFrom = from
        val fixedUntil = until
        val fixedSpan = span
        val timesLeft = count
        fun build(startDay: LocalDate): TaskRecurrence? {
            var full = rule
            var last = fixedUntil
            if (fixedSpan != null) {
                val unit = when (fixedSpan.first) {
                    "tag", "tage" -> RecurrenceFrequency.Daily
                    "woche", "wochen" -> RecurrenceFrequency.Weekly
                    "monat", "monate" -> RecurrenceFrequency.Monthly
                    else -> RecurrenceFrequency.Yearly
                }
                last = RecurrenceRule.add(startDay, unit, fixedSpan.second)?.minus(DatePeriod(days = 1)) ?: return null // beyond the year 9999
            }
            if (last != null) full += ";UNTIL=" + RecurrenceRule.compact(last)
            val parsed = RecurrenceRule.parse(full) ?: return null
            // A plain interval counts from the day it was done, unless it has its own start or is said to be fixed.
            val afterDone = parsed.isPlainInterval && (forDone ?: (ownFrom == null))
            val recurrence = TaskRecurrence(parsed.toString(), if (afterDone) TaskRecurrence.FROM_DONE else TaskRecurrence.FROM_DUE, startDay, timesLeft, text).anchored()
            return if (recurrence.first() == null) null else recurrence
        }
        val found = build(ownFrom ?: today) ?: return null
        return Found(start, end, found, ownFrom != null, ::build)
    }

    /**
     * The last day after "bis" at [index] ("zum 1.1.", "Ende des Jahres", "Ende März", "15. März", or any day of the
     * quick entry), and where it ends. An end of a period ("Monatsende", "Ende März", "15. März") counts from [from] (the
     * recurrence's own start, "ab …") or today; any other day from today.
     */
    fun untilAt(input: String, index: Int, today: LocalDate, from: LocalDate? = null): TaskInput.DayMatch? {
        if (index > input.length) return null
        val at = index + (untilLead.matchAt(input, index)?.length() ?: 0)
        val m = (if (at < input.length) untilEnd.matchAt(input, at) else null) ?: return TaskInput.dayAt(input, at, today)
        return endOf(m, if (from != null && from > today) from else today)?.let { TaskInput.DayMatch(it, m.range.last + 1) }
    }

    private fun endOf(m: MatchResult, since: LocalDate): LocalDate? {
        fun yearOf(group: String) = m.g(group)?.value?.toInt()
        fun monthOf(group: String) = months.indexOf(m.g(group)!!.value.lowercase()) + 1
        fun lastOf(year: Int, month: Int) = if (year in 1..9999) LocalDate(year, month, RecurrenceRule.daysInMonth(year, month)) else null
        // The day in the given year; without one the next such day from the start on (29 February: up to eight years away).
        fun on(month: Int, day: Int, year: Int?): LocalDate? {
            for (y in (year ?: since.year)..(year ?: minOf(since.year + 8, 9999))) {
                if (day < 1 || day > RecurrenceRule.daysInMonth(y, month)) continue
                val date = LocalDate(y, month, day)
                if (year != null || date >= since) return date
            }
            return null
        }
        val thisMonth = since.month.ordinal + 1

        if (m.g("year") != null) return lastOf(yearOf("y1") ?: (since.year + if (m.g("ny") != null) 1 else 0), 12)
        if (m.g("month") != null) {
            return if (m.g("nm") == null) lastOf(since.year, thisMonth)
            else if (thisMonth == 12) lastOf(since.year + 1, 1) else lastOf(since.year, thisMonth + 1)
        }
        if (m.g("quarter") != null) return lastOf(since.year, (thisMonth - 1) / 3 * 3 + 3)
        // A week ends on Sunday.
        if (m.g("week") != null) {
            val days = 7 - since.dayOfWeek.isoDayNumber + if (m.g("nw") != null) 7 else 0
            return RecurrenceRule.valid(since.plus(DatePeriod(days = days)))
        }
        m.g("eve")?.let { return on(12, if (it.value.equals("silvester", ignoreCase = true)) 31 else 24, null) }
        if (m.g("mon1") != null) {
            val month = monthOf("mon1")
            return lastOf(yearOf("y2") ?: if (month >= thisMonth) since.year else since.year + 1, month)
        }
        return on(monthOf("mon2"), m.g("d")!!.value.toInt(), yearOf("y3"))
    }

    private fun number(text: String): Int = when (text.lowercase()) {
        "zwei", "zweite", "zweiten", "andere", "anderen" -> 2
        "drei", "dritte", "dritten" -> 3
        "vier", "vierte", "vierten" -> 4
        "fünf", "fünfte", "fünften" -> 5
        "sechs" -> 6
        "sieben" -> 7
        "acht" -> 8
        "neun" -> 9
        "zehn" -> 10
        "elf" -> 11
        "zwölf" -> 12
        else -> text.trimEnd('.').toInt()
    }

    private fun interval(m: MatchResult): String {
        val n = m.g("n")?.let { number(it.value) } ?: m.g("o")?.let { number(it.value) } ?: m.g("w")?.let { number(it.value) } ?: 1
        return if (n == 1) "" else ";INTERVAL=$n"
    }

    private fun code(word: String): String {
        val w = word.lowercase()
        // "so" is Sonntag, "sa" Samstag; "mi" Mittwoch, "mo" Montag; "do" Donnerstag, "di" Dienstag.
        return rfc[codes.indexOfFirst { w.startsWith(it) }]
    }

    private fun words(list: String) = list.split(andRegex).map { it.trim() }.filter { it.isNotEmpty() }

    private fun placeNumber(word: String): Int = when (word.lowercase()) {
        "ersten" -> 1
        "zweiten" -> 2
        "dritten" -> 3
        "vierten" -> 4
        "fünften" -> 5
        "letzten" -> -1
        "vorletzten" -> -2
        else -> word.trimEnd('.').toInt()
    }

    /** "2. und 4. Dienstag" (one weekday for all places) or "1. Mo und 3. Fr" (each its own): 2TU,4TU / 1MO,3FR. */
    private fun places(text: String): String {
        val tokens = text.trim().split(Regex("$AND|$S", RegexOption.IGNORE_CASE)).filter { it.isNotEmpty() }
        val result = mutableListOf<String>()
        val open = mutableListOf<Int>()
        for (t in tokens) {
            if (placeRegex.matches(t)) open += placeNumber(t)
            else {
                result += open.map { "$it${code(t)}" }
                open.clear()
            }
        }
        return result.joinToString(",")
    }

    private fun dateOf(text: String): Pair<Int, Int>? {
        val parts = text.trim().split(Regex("[ \\t\\u00A0.]+")).filter { it.isNotEmpty() }
        val day = parts[0].toInt()
        val month = parts[1].toIntOrNull() ?: (months.indexOf(parts[1].lowercase()) + 1)
        return if (month in 1..12 && day >= 1 && day <= RecurrenceRule.daysInMonth(2028, month)) day to month else null
    }

    private fun monthDays(m: MatchResult) = words((m.g("md") ?: m.g("md2"))!!.value).joinToString(",") { it.trimEnd('.') }

    private fun rule(shape: Shape, m: MatchResult): String? {
        val mon = m.g("mon")
        val monthPart = if (mon != null) ";BYMONTH=${months.indexOf(mon.value.lowercase()) + 1}" else ""
        val frequency = if (mon != null) "YEARLY" else "MONTHLY"
        return when (shape) {
            Shape.Daily -> "FREQ=DAILY" + interval(m)
            Shape.Workdays -> "FREQ=WEEKLY;BYDAY=$WORKDAYS"
            Shape.Weekend -> "FREQ=WEEKLY;BYDAY=SA"
            Shape.Weekly, Shape.Weekdays -> {
                val every = if (m.g("o") != null || m.g("n") != null || m.g("w") != null) interval(m)
                else if (m.value.contains("14") || m.value.contains("vierzehn", ignoreCase = true)) ";INTERVAL=2" else ""
                val list = m.g("days")?.value ?: m.g("adv")?.value
                "FREQ=WEEKLY" + every + (if (list == null) "" else ";BYDAY=" + words(list).joinToString(",") { code(it) })
            }
            Shape.Monthly -> {
                val every = when {
                    m.g("q") != null -> ";INTERVAL=3"
                    m.g("h") != null -> ";INTERVAL=6"
                    else -> interval(m)
                }
                when {
                    m.g("md") != null -> "FREQ=MONTHLY$every;BYMONTHDAY=${monthDays(m)}"
                    m.g("last") != null -> "FREQ=MONTHLY$every;BYMONTHDAY=-1"
                    m.g("places") != null -> "FREQ=MONTHLY$every;BYDAY=${places(m.g("places")!!.value)}"
                    else -> "FREQ=MONTHLY$every"
                }
            }
            Shape.MonthDays -> "FREQ=MONTHLY;BYMONTHDAY=${monthDays(m)}"
            Shape.MonthEdge -> "FREQ=MONTHLY;BYMONTHDAY=" + when {
                m.g("first") != null -> "1"
                m.g("edge")?.value.equals("vorletzten", ignoreCase = true) -> "-2"
                else -> "-1"
            }
            Shape.PlaceDays -> "FREQ=$frequency$monthPart;BYDAY=${places(m.g("places")!!.value)}"
            Shape.PlaceWorkday -> "FREQ=$frequency$monthPart;BYDAY=$WORKDAYS;BYSETPOS=${placeNumber(m.g("place")!!.value)}"
            Shape.Yearly -> {
                val date = m.g("date") ?: return "FREQ=YEARLY" + interval(m)
                val (d, mo) = dateOf(date.value) ?: return null
                "FREQ=YEARLY${interval(m)};BYMONTH=$mo;BYMONTHDAY=$d"
            }
            Shape.YearDate -> {
                val (d, mo) = dateOf(m.g("date")!!.value) ?: return null
                "FREQ=YEARLY;BYMONTH=$mo;BYMONTHDAY=$d"
            }
            Shape.Quarter -> if (m.g("first") != null) "FREQ=YEARLY;BYMONTH=1,4,7,10;BYMONTHDAY=1" else "FREQ=YEARLY;BYMONTH=3,6,9,12;BYMONTHDAY=-1"
        }
    }
}
