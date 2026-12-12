package dev.welles.notes.feature.tasks

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

enum class RecurrenceFrequency { Daily, Weekly, Monthly, Yearly }

/** A weekday of `BYDAY`, with its place in the month (1 = first, −1 = last) or none (every such day). */
data class RecurrenceWeekday(val ordinal: Int?, val day: DayOfWeek)

/**
 * The subset of an iCalendar RRULE (RFC 5545) that tasks understand; see `docs/recurring-tasks.md`. Same rules as the
 * server's `RecurrenceRule` (shared cases in `api/recurrence-cases.json`). Deliberately unlike RFC 5545, a day of the
 * month that a month does not have falls on its last day instead of being skipped. Days run from 0001 to 9999, as on
 * the server.
 */
class RecurrenceRule private constructor(
    val frequency: RecurrenceFrequency,
    val interval: Int,
    val byDay: List<RecurrenceWeekday>,
    val byMonthDay: List<Int>,
    val byMonth: List<Int>,
    val bySetPos: List<Int>,
    val until: LocalDate?,
) {
    /** Only an interval ("jede Woche"), no day it is anchored to: the only kind that may count from the day it was done. */
    val isPlainInterval: Boolean get() = byDay.isEmpty() && byMonthDay.isEmpty() && byMonth.isEmpty() && bySetPos.isEmpty()

    /** The same rule ending on [until] (null = no end). */
    fun withUntil(until: LocalDate?): RecurrenceRule = RecurrenceRule(frequency, interval, byDay, byMonthDay, byMonth, bySetPos, until)

    /** Normalised: fixed order of the parts, upper case, INTERVAL only when not 1, no WKST. */
    override fun toString(): String = buildString {
        append("FREQ=").append(frequency.name.uppercase())
        if (interval != 1) append(";INTERVAL=").append(interval)
        if (byMonth.isNotEmpty()) append(";BYMONTH=").append(byMonth.joinToString(","))
        if (byMonthDay.isNotEmpty()) append(";BYMONTHDAY=").append(byMonthDay.joinToString(","))
        if (byDay.isNotEmpty()) append(";BYDAY=").append(byDay.joinToString(",") { (it.ordinal?.toString() ?: "") + code(it.day) })
        if (bySetPos.isNotEmpty()) append(";BYSETPOS=").append(bySetPos.joinToString(","))
        until?.let { append(";UNTIL=").append(compact(it)) }
    }

    /** The first day of the rule anchored on [start] that is after [after] (and not before start, not after UNTIL). */
    fun after(start: LocalDate, after: LocalDate): LocalDate? {
        val periods = when (frequency) {
            RecurrenceFrequency.Daily -> (after.toEpochDays() - start.toEpochDays()).toInt()
            RecurrenceFrequency.Weekly -> ((weekOf(after).toEpochDays() - weekOf(start).toEpochDays()) / 7).toInt()
            RecurrenceFrequency.Monthly -> after.year * 12 + after.month.ordinal - (start.year * 12 + start.month.ordinal)
            RecurrenceFrequency.Yearly -> after.year - start.year
        }
        // Truncated towards zero, as on the server.
        val first = maxOf(0, periods / interval)
        for (i in 0 until MAX_PERIODS) {
            val days = candidates(start, (first + i) * interval) ?: return null // beyond the year 9999
            for (day in days) {
                if (until != null && day > until) return null
                if (day >= start && day > after) return day
            }
        }
        return null
    }

    /**
     * The first day from [start] on, whatever the interval ("jeden zweiten Montag" made on a Thursday: the coming
     * Monday). A new recurrence is anchored on it.
     */
    fun firstFrom(start: LocalDate): LocalDate? = if (start == MIN_DAY) null
    else RecurrenceRule(frequency, 1, byDay, byMonthDay, byMonth, bySetPos, until).after(start, start.minus(DatePeriod(days = 1)))

    /** The days of the [period]-th period after the one of [start], ascending; null beyond the year 9999. */
    private fun candidates(start: LocalDate, period: Int): List<LocalDate>? = when (frequency) {
        RecurrenceFrequency.Daily -> plusDays(start, period.toLong())?.let { listOf(it) }
        RecurrenceFrequency.Weekly -> {
            val week = plusDays(weekOf(start), 7L * period)
            if (week == null) null
            else {
                val days = if (byDay.isEmpty()) listOf(mondayIndex(start.dayOfWeek)) else byDay.map { mondayIndex(it.day) }
                days.map { plusDays(week, it.toLong()) ?: return null }.sorted()
            }
        }
        RecurrenceFrequency.Monthly -> {
            val months = start.year * 12 + start.month.ordinal + period
            val year = months / 12
            if (year > MAX_YEAR) null else setPos(inMonth(year, months % 12 + 1, start.day))
        }
        RecurrenceFrequency.Yearly -> {
            val year = start.year + period
            if (year > MAX_YEAR) emptyList()
            else setPos((byMonth.ifEmpty { listOf(start.month.ordinal + 1) }).flatMap { inMonth(year, it, start.day) }.distinct().sorted())
        }
    }

    private fun inMonth(year: Int, month: Int, startDay: Int): List<LocalDate> {
        val days = daysInMonth(year, month)
        val result: List<Int> = when {
            byMonthDay.isNotEmpty() -> byMonthDay.map { d -> if (d > 0) minOf(d, days) else maxOf(1, days + d + 1) }
            byDay.isNotEmpty() -> {
                val first = LocalDate(year, month, 1).dayOfWeek.isoDayNumber % 7 // Sunday = 0, as .NET
                byDay.flatMap { d ->
                    val firstOf = 1 + ((d.day.isoDayNumber % 7) - first + 7) % 7
                    val all = (0 until 5).map { firstOf + 7 * it }.filter { it <= days }
                    val n = d.ordinal ?: return@flatMap all
                    val i = if (n > 0) n - 1 else all.size + n
                    if (i >= 0 && i < all.size) listOf(all[i]) else emptyList()
                }
            }
            else -> listOf(minOf(startDay, days))
        }
        return result.distinct().sorted().map { LocalDate(year, month, it) }
    }

    private fun setPos(days: List<LocalDate>): List<LocalDate> {
        if (bySetPos.isEmpty()) return days
        return bySetPos.mapNotNull { p ->
            if (p > 0) days.getOrNull(p - 1) else days.getOrNull(days.size + p)
        }.distinct().sorted()
    }

    companion object {
        /** At most this many periods are looked at for a next day (a rule whose days are rare, like a fifth Monday). */
        private const val MAX_PERIODS = 1000
        const val MAX_LENGTH = 500
        private const val MAX_YEAR = 9999
        private val MIN_DAY = LocalDate(1, 1, 1)

        private val wellFormedPattern = Regex("^[A-Za-z][A-Za-z-]*=[^;=]+(;[A-Za-z][A-Za-z-]*=[^;=]+)*$")
        private val weekdayPattern = Regex("^([+-]?[0-9]{1,2})?(MO|TU|WE|TH|FR|SA|SU)$")
        private val timePattern = Regex("^T[0-9]{6}Z?$")
        private val codes = listOf("MO", "TU", "WE", "TH", "FR", "SA", "SU")

        fun code(day: DayOfWeek) = codes[day.isoDayNumber - 1]
        private fun dayOf(code: String) = DayOfWeek(codes.indexOf(code) + 1)

        /** Monday = 0 … Sunday = 6 (weeks start on Monday). */
        private fun mondayIndex(day: DayOfWeek) = day.isoDayNumber - 1
        private fun weekOf(day: LocalDate) = day.minus(DatePeriod(days = mondayIndex(day.dayOfWeek)))

        fun compact(day: LocalDate) = day.year.toString().padStart(4, '0') + day.month.ordinal.plus(1).toString().padStart(2, '0') + day.day.toString().padStart(2, '0')

        internal fun daysInMonth(year: Int, month: Int): Int = when (month) {
            2 -> if (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)) 29 else 28
            4, 6, 9, 11 -> 30
            else -> 31
        }

        /** A day within 0001–9999, else null (the server's range). */
        internal fun valid(day: LocalDate): LocalDate? = day.takeIf { it.year in 1..MAX_YEAR }

        private fun plusDays(day: LocalDate, n: Long): LocalDate? = runCatching { valid(day.plus(DatePeriod(days = n.toInt()))) }.getOrNull()

        /** `KEY=VALUE;…`, whether understood or not: what the sync accepts (a newer version's rule is kept as it is). */
        fun isWellFormed(rule: String?): Boolean = rule != null && rule.length in 1..MAX_LENGTH && wellFormedPattern.matches(rule)

        /** [day] plus [count] of the frequency's units (a month's day that does not exist: its last); null beyond 9999. */
        fun add(day: LocalDate, frequency: RecurrenceFrequency, count: Int): LocalDate? = runCatching {
            valid(
                when (frequency) {
                    RecurrenceFrequency.Daily -> day.plus(DatePeriod(days = count))
                    RecurrenceFrequency.Weekly -> day.plus(DatePeriod(days = 7 * count))
                    RecurrenceFrequency.Monthly -> day.plus(DatePeriod(months = count))
                    RecurrenceFrequency.Yearly -> day.plus(DatePeriod(years = count))
                },
            )
        }.getOrNull()

        /** Positive ascending, then negative from the furthest from the end (−2 before −1). */
        private fun orderKey(n: Int) = if (n > 0) n else 100 + n

        private fun numbers(value: String, max: Int, allowNegative: Boolean, into: MutableList<Int>): Boolean {
            for (item in value.split(',')) {
                val n = item.toIntOrNull() ?: return false
                if (n == 0 || n > max || n < (if (allowNegative) -max else 1)) return false
                into += n
            }
            return true
        }

        private fun day8(text: String): LocalDate? {
            if (text.length != 8 || !text.all { it in '0'..'9' }) return null
            val y = text.substring(0, 4).toInt()
            if (y < 1) return null
            return runCatching { LocalDate(y, text.substring(4, 6).toInt(), text.substring(6, 8).toInt()) }.getOrNull()
        }

        /** The rule, if this version understands it (null otherwise), already normalised. */
        fun parse(rule: String?): RecurrenceRule? {
            if (!isWellFormed(rule)) return null
            val parts = LinkedHashMap<String, String>()
            for (part in rule!!.split(';')) {
                val eq = part.indexOf('=')
                if (parts.put(part.substring(0, eq).uppercase(), part.substring(eq + 1).uppercase()) != null) return null
            }
            var frequency = when (parts["FREQ"]) {
                "DAILY" -> RecurrenceFrequency.Daily
                "WEEKLY" -> RecurrenceFrequency.Weekly
                "MONTHLY" -> RecurrenceFrequency.Monthly
                "YEARLY" -> RecurrenceFrequency.Yearly
                else -> return null
            }
            var interval = 1
            var byDay = mutableListOf<RecurrenceWeekday>()
            val byMonthDay = mutableListOf<Int>()
            val byMonth = mutableListOf<Int>()
            var bySetPos = mutableListOf<Int>()
            var until: LocalDate? = null
            for ((key, value) in parts) {
                when (key) {
                    "FREQ" -> {}
                    "WKST" -> if (value != "MO") return null
                    "INTERVAL" -> {
                        if (!value.all { it in '0'..'9' }) return null
                        interval = value.toIntOrNull()?.takeIf { it in 1..999 } ?: return null
                    }
                    "BYDAY" -> for (item in value.split(',')) {
                        val m = weekdayPattern.matchEntire(item) ?: return null
                        val ordinal = m.groupValues[1].takeIf { it.isNotEmpty() }?.toInt()
                        if (ordinal != null && (ordinal == 0 || ordinal < -5 || ordinal > 5)) return null
                        byDay += RecurrenceWeekday(ordinal, dayOf(m.groupValues[2]))
                    }
                    "BYMONTHDAY" -> if (!numbers(value, 31, true, byMonthDay)) return null
                    "BYMONTH" -> if (!numbers(value, 12, false, byMonth)) return null
                    "BYSETPOS" -> if (!numbers(value, 31, true, bySetPos)) return null
                    "UNTIL" -> {
                        if (value.length < 8) return null
                        until = day8(value.substring(0, 8)) ?: return null
                        if (value.length > 8 && !timePattern.matches(value.substring(8))) return null
                    }
                    else -> return null // COUNT, BYWEEKNO, BYYEARDAY, BYHOUR, …: not this version's
                }
            }

            var ordinals = byDay.any { it.ordinal != null }
            var plainDays = byDay.isNotEmpty() && !ordinals
            // "werktags" as FREQ=DAILY;BYDAY=MO,…,FR (as an AI likes to write it) is the weekly rule.
            if (frequency == RecurrenceFrequency.Daily && interval == 1 && plainDays && byMonthDay.isEmpty() && byMonth.isEmpty() && bySetPos.isEmpty())
                frequency = RecurrenceFrequency.Weekly
            // "the first Thursday" as BYDAY=TH;BYSETPOS=1 is BYDAY=1TH.
            if ((frequency == RecurrenceFrequency.Monthly || frequency == RecurrenceFrequency.Yearly) && plainDays && byDay.size == 1 && bySetPos.size == 1 && bySetPos[0] in -5..5) {
                byDay = mutableListOf(RecurrenceWeekday(bySetPos[0], byDay[0].day))
                bySetPos = mutableListOf()
                ordinals = true
                plainDays = false
            }
            if (ordinals && byDay.any { it.ordinal == null }) return null
            val valid = when (frequency) {
                RecurrenceFrequency.Daily -> byDay.isEmpty() && byMonthDay.isEmpty() && byMonth.isEmpty() && bySetPos.isEmpty()
                RecurrenceFrequency.Weekly -> !ordinals && byMonthDay.isEmpty() && byMonth.isEmpty() && bySetPos.isEmpty()
                // Either days of the month or weekdays; weekdays need a place (1TH) or BYSETPOS (the first of MO–FR).
                RecurrenceFrequency.Monthly -> byMonth.isEmpty() && !(byDay.isNotEmpty() && byMonthDay.isNotEmpty()) &&
                    (if (bySetPos.isEmpty()) !plainDays else plainDays)
                // As monthly, within the months of BYMONTH (needed for weekdays and days of the month).
                RecurrenceFrequency.Yearly -> !(byDay.isNotEmpty() && byMonthDay.isNotEmpty()) && (if (bySetPos.isEmpty()) !plainDays else plainDays) &&
                    (byDay.isEmpty() && byMonthDay.isEmpty() || byMonth.isNotEmpty())
            }
            if (!valid) return null
            return RecurrenceRule(
                frequency, interval,
                byDay.distinct().sortedWith(compareBy({ orderKey(it.ordinal ?: 0) }, { mondayIndex(it.day) })),
                byMonthDay.distinct().sortedBy(::orderKey),
                byMonth.distinct().sorted(),
                bySetPos.distinct().sortedBy(::orderKey),
                until,
            )
        }
    }
}

/**
 * The `recurrence` of a task: an RRULE ([RecurrenceRule]), whether the next day counts from the rule's days (`due`) or
 * from the day it was done (`done`, only for a plain interval), the day it is anchored on, how many times are left (null
 * = no limit) and the words it was recognised from. Same as the server's `TaskRecurrence`.
 */
data class TaskRecurrence(val rule: String, val from: String, val start: LocalDate, val remaining: Int? = null, val input: String? = null) {
    /** The rule if this version understands it (and [from]). */
    val understood: RecurrenceRule? get() = if (from == FROM_DUE || from == FROM_DONE) RecurrenceRule.parse(rule) else null

    /** Counts from the day it was done: only a plain interval does. */
    val afterDone: Boolean get() = from == FROM_DONE && understood?.isPlainInterval == true

    /**
     * The day after ticking it off on [today] while planned for [due]; null when it ends (UNTIL passed, no time left)
     * or the rule is not understood: then ticking off is done for good. A missed day is not made up: from a fixed rule,
     * the first day after both the planned day and today.
     */
    fun next(due: LocalDate?, today: LocalDate): LocalDate? {
        val rule = understood ?: return null
        if (remaining != null && remaining <= 1) return null
        if (afterDone) {
            val next = RecurrenceRule.add(today, rule.frequency, rule.interval) ?: return null
            return if (rule.until != null && next > rule.until) null else next
        }
        return rule.after(start, if (due != null && due > today) due else today)
    }

    /** The next day when skipping this one: as [next], but it costs none of the times left. */
    fun nextSkipping(due: LocalDate?, today: LocalDate): LocalDate? = copy(remaining = null).next(due, today)

    /** The first day: [start] for a plain interval counted from done, else the rule's first day from it on. */
    fun first(): LocalDate? =
        if (afterDone) start.takeIf { understood!!.until.let { u -> u == null || start <= u } } else understood?.firstFrom(start)

    /** A new recurrence made on [start]: anchored on its first day (unchanged if it has none). */
    fun anchored(): TaskRecurrence = first()?.let { copy(start = it) } ?: this

    /**
     * The same recurrence ending on [until] (null = no end); unchanged if the rule is not understood. The words it was
     * recognised from stay only if they name no end (one set here does not count).
     */
    fun withUntil(until: LocalDate?): TaskRecurrence = understood?.let { r ->
        copy(rule = r.withUntil(until).toString(), input = if (r.until == null || wordsNameNoEnd()) input else null)
    } ?: this

    private fun wordsNameNoEnd(): Boolean = input?.let { words ->
        RecurrenceInput.find(words, start)?.takeIf { it.start == 0 && it.end == words.length }?.recurrence?.understood?.let { it.until == null }
    } == true

    /** The next [count] days after [due] as if done each time on its day (editor preview). */
    fun preview(due: LocalDate, count: Int): List<LocalDate> {
        val days = mutableListOf<LocalDate>()
        var r = this
        var day = due
        while (days.size < count) {
            val next = r.next(day, day) ?: break
            days += next
            day = next
            r.remaining?.let { r = r.copy(remaining = it - 1) }
        }
        return days
    }

    /** Writes the known fields into [into] (keeping others and their order); null fields are left out. */
    fun toJson(into: JsonObject? = null): JsonObject {
        val map = LinkedHashMap<String, JsonElement>(into ?: emptyMap())
        map["rule"] = JsonPrimitive(rule)
        map["from"] = JsonPrimitive(from)
        map["start"] = JsonPrimitive(start.toString())
        if (remaining != null) map["remaining"] = JsonPrimitive(remaining) else map.remove("remaining")
        if (input != null) map["input"] = JsonPrimitive(input) else map.remove("input")
        return JsonObject(map)
    }

    /** "Jeden 1. Donnerstag", "1 Woche nach Erledigung", "Werktags, bis 31.03.2027, noch 3×"; same as the server. */
    fun label(): String = RecurrenceLabel.of(this)

    companion object {
        const val FROM_DUE = "due"
        const val FROM_DONE = "done"
        const val MAX_INPUT = 200

        private fun string(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeIf { it.isString }?.content

        /** From the JSON of `recurrence`; null if it is not an object of this shape (then it is not used here). */
        fun fromJson(element: JsonElement?): TaskRecurrence? {
            val o = element as? JsonObject ?: return null
            val rule = string(o["rule"]) ?: return null
            val from = string(o["from"]) ?: return null
            val startText = string(o["start"]) ?: return null
            if (!Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}$").matches(startText)) return null
            val start = runCatching { LocalDate.parse(startText) }.getOrNull()?.takeIf { it.year >= 1 } ?: return null
            val remaining = when (val r = o["remaining"]) {
                null, is kotlinx.serialization.json.JsonNull -> null
                is JsonPrimitive -> if (r.isString) return null else r.content.toIntOrNull() ?: return null
                else -> return null
            }
            val input = when (val i = o["input"]) {
                null, is kotlinx.serialization.json.JsonNull -> null
                else -> string(i) ?: return null
            }
            return TaskRecurrence(rule, from, start, remaining, input)
        }
    }
}

/** How a recurrence reads (German). Same texts as the server's (cases in `api/recurrence-cases.json`). */
object RecurrenceLabel {
    private val names = mapOf(
        DayOfWeek.MONDAY to "Montag", DayOfWeek.TUESDAY to "Dienstag", DayOfWeek.WEDNESDAY to "Mittwoch", DayOfWeek.THURSDAY to "Donnerstag",
        DayOfWeek.FRIDAY to "Freitag", DayOfWeek.SATURDAY to "Samstag", DayOfWeek.SUNDAY to "Sonntag",
    )
    private val short = mapOf(
        DayOfWeek.MONDAY to "Mo", DayOfWeek.TUESDAY to "Di", DayOfWeek.WEDNESDAY to "Mi", DayOfWeek.THURSDAY to "Do",
        DayOfWeek.FRIDAY to "Fr", DayOfWeek.SATURDAY to "Sa", DayOfWeek.SUNDAY to "So",
    )
    private val months = listOf("Januar", "Februar", "März", "April", "Mai", "Juni", "Juli", "August", "September", "Oktober", "November", "Dezember")
    private val workdays = listOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)

    const val UNKNOWN = "Wiederholung (unbekannt)"

    /** "Montag" … "Sonntag". */
    fun weekdayName(day: DayOfWeek): String = names.getValue(day)

    /** "03.12.2026". */
    fun date(day: LocalDate): String = "${two(day.day)}.${two(day.month.ordinal + 1)}.${day.year}"

    private fun two(n: Int) = n.toString().padStart(2, '0')

    fun of(r: TaskRecurrence): String {
        val rule = r.understood ?: return UNKNOWN
        var text = if (r.afterDone) afterDone(rule) else fixed(rule, r.start)
        rule.until?.let { text += ", bis ${two(it.day)}.${two(it.month.ordinal + 1)}.${it.year.toString().padStart(4, '0')}" }
        r.remaining?.let { text += ", noch $it×" }
        return text
    }

    private fun afterDone(rule: RecurrenceRule): String {
        val n = rule.interval
        val unit = when (rule.frequency) {
            RecurrenceFrequency.Daily -> if (n == 1) "Tag" else "Tage"
            RecurrenceFrequency.Weekly -> if (n == 1) "Woche" else "Wochen"
            RecurrenceFrequency.Monthly -> if (n == 1) "Monat" else "Monate"
            RecurrenceFrequency.Yearly -> if (n == 1) "Jahr" else "Jahre"
        }
        return "$n $unit nach Erledigung"
    }

    private fun every(rule: RecurrenceRule): String {
        val n = rule.interval
        return if (n == 1) when (rule.frequency) {
            RecurrenceFrequency.Daily -> "Jeden Tag"
            RecurrenceFrequency.Weekly -> "Jede Woche"
            RecurrenceFrequency.Monthly -> "Jeden Monat"
            RecurrenceFrequency.Yearly -> "Jedes Jahr"
        } else when (rule.frequency) {
            RecurrenceFrequency.Daily -> "Alle $n Tage"
            RecurrenceFrequency.Weekly -> "Alle $n Wochen"
            RecurrenceFrequency.Monthly -> "Alle $n Monate"
            RecurrenceFrequency.Yearly -> "Alle $n Jahre"
        }
    }

    private fun fixed(rule: RecurrenceRule, start: LocalDate): String {
        val one = rule.interval == 1
        when (rule.frequency) {
            RecurrenceFrequency.Daily -> return every(rule)
            RecurrenceFrequency.Weekly -> {
                if (rule.byDay.isEmpty()) return every(rule)
                val days = rule.byDay.map { it.day }
                if (days == workdays) return if (one) "Werktags" else every(rule) + " werktags"
                val which = if (days.size == 1) names.getValue(days[0]) else join(days.map { short.getValue(it) })
                return if (one) "Jeden $which" else every(rule) + " am " + which
            }
            RecurrenceFrequency.Monthly -> {
                val inMonth = inMonth(rule, start.day)
                return if (one) "Jeden " + inMonth + monthSuffix(rule) else every(rule) + " am " + inMonth + monthSuffix(rule)
            }
            RecurrenceFrequency.Yearly -> {
                val ms = rule.byMonth.ifEmpty { listOf(start.month.ordinal + 1) }
                if (rule.byDay.isEmpty() && rule.bySetPos.isEmpty()) {
                    val monthDays = rule.byMonthDay.ifEmpty { listOf(start.day) }
                    if (monthDays == listOf(1) && ms == listOf(1, 4, 7, 10)) return if (one) "Jeden Quartalsanfang" else every(rule) + " am Quartalsanfang"
                    if (monthDays == listOf(-1) && ms == listOf(3, 6, 9, 12)) return if (one) "Jedes Quartalsende" else every(rule) + " am Quartalsende"
                    if (monthDays.size == 1 && monthDays[0] > 0 && ms.size == 1) return every(rule) + " am ${two(monthDays[0])}.${two(ms[0])}."
                }
                return every(rule) + " am " + inMonth(rule, start.day) + " im " + join(ms.map { months[it - 1] })
            }
        }
    }

    /** "im Monat" after a day counted from the end or a workday ("Jeden letzten Tag im Monat"). */
    private fun monthSuffix(rule: RecurrenceRule) = if (rule.byMonthDay.any { it < 0 } || rule.bySetPos.isNotEmpty()) " im Monat" else ""

    /** The day(s) within a month: "15.", "1. und 15.", "letzten Tag", "1. Donnerstag", "letzten Werktag". */
    private fun inMonth(rule: RecurrenceRule, startDay: Int): String {
        if (rule.bySetPos.isNotEmpty()) {
            val days = rule.byDay.map { it.day }
            val what = when {
                days == workdays -> "Werktag"
                days.size == 1 -> names.getValue(days[0])
                else -> join(days.map { short.getValue(it) }) + "-Tag"
            }
            return join(rule.bySetPos.map(::ordinal)) + " " + what
        }
        if (rule.byDay.isNotEmpty()) {
            // "2. und 4. Dienstag" when all are the same weekday, else "1. Mo und 3. Fr".
            if (rule.byDay.map { it.day }.distinct().size == 1) return join(rule.byDay.map { ordinal(it.ordinal!!) }) + " " + names.getValue(rule.byDay[0].day)
            return join(rule.byDay.map { ordinal(it.ordinal!!) + " " + short.getValue(it.day) })
        }
        val monthDays = rule.byMonthDay.ifEmpty { listOf(startDay) }
        val text = join(monthDays.map(::ordinal))
        return if (monthDays.any { it < 0 }) "$text Tag" else text
    }

    /** "1.", "letzten", "vorletzten", "drittletzten", "6.-letzten". */
    private fun ordinal(n: Int): String = when {
        n > 0 -> "$n."
        n == -1 -> "letzten"
        n == -2 -> "vorletzten"
        n == -3 -> "drittletzten"
        n == -4 -> "viertletzten"
        n == -5 -> "fünftletzten"
        else -> "${-n}.-letzten"
    }

    private fun join(items: List<String>): String =
        if (items.size <= 1) items.joinToString("") else items.dropLast(1).joinToString(", ") + " und " + items.last()
}
