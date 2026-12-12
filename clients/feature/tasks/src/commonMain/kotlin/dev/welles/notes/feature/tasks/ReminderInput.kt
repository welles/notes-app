package dev.welles.notes.feature.tasks

import kotlinx.datetime.LocalTime

/** A place the quick entry can name ("wenn ich zuhause bin"): its id and name. */
data class PlaceName(val id: String, val name: String)

/**
 * Reminders in the quick entry (docs/task-reminders.md, step 4), found by [TaskInput]: a time ("um 15 Uhr", "9:30",
 * "um 8") becomes a reminder on the task's day, a place by its name ("wenn ich zuhause bin", "bei Ankunft im Büro", "wenn
 * ich die Arbeit verlasse") a reminder on arriving or leaving. Same rules and cases as the server's `ReminderInput`
 * (`api/task-reminder-input-cases.json`).
 */
object ReminderInput {
    /** A time or place reminder at [start, end) of the input. */
    data class Found(val start: Int, val end: Int, val reminder: TaskReminder)

    private const val S = "[ \\t\\u00A0]+"
    private const val E = "(?![\\p{L}\\p{N}])"

    // "um 15 Uhr", "15 Uhr", "15:30 Uhr", "15.30 Uhr", "um 15:30", "15:30", and "um 9" only at the end or before a comma and
    // the like ("um 2 Wochen verschieben", "um 8 Brötchen" are no times). Not the end of a range ("10-12 Uhr").
    private val timePattern = Regex(
        "(?<![\\p{L}\\p{N}.:\\-–])(?:" +
            "(?:um$S)?(?<h1>[01]?[0-9]|2[0-3])(?:[:.](?<m1>[0-5][0-9]))?${S}uhr" +
            "|um$S(?<h2>[01]?[0-9]|2[0-3]):(?<m2>[0-5][0-9])" +
            "|um$S(?<h4>[01]?[0-9]|2[0-3])(?=[ \\t\\u00A0]*(?:$|[,;!?]))" +
            "|(?<h3>[01]?[0-9]|2[0-3]):(?<m3>[0-5][0-9])" +
            ")(?![\\p{L}\\p{N}]|[.:][0-9])",
        RegexOption.IGNORE_CASE,
    )

    private fun free(start: Int, end: Int, taken: List<IntRange>) = taken.none { start < it.last + 1 && it.first < end }

    /** The first time in [input] outside [taken]. */
    fun findTime(input: String, taken: List<IntRange>): Found? {
        for (m in timePattern.findAll(input)) {
            val start = m.range.first
            val end = m.range.last + 1
            if (!free(start, end, taken)) continue
            val g = m.groups
            val h = (g["h1"] ?: g["h2"] ?: g["h3"] ?: g["h4"])!!.value.toInt()
            val min = (g["m1"] ?: g["m2"] ?: g["m3"])?.value?.toInt() ?: 0
            return Found(start, end, TaskReminder.Due(LocalTime(h, min)))
        }
        return null
    }

    /** Other words for a place named "Zuhause". */
    private val homeWords = listOf("zuhause", "zu hause", "daheim")

    private val homeComing = Regex("(?<![\\p{L}\\p{N}])wenn${S}ich${S}nach${S}hause${S}komme$E", RegexOption.IGNORE_CASE)

    private fun isHome(name: String) = name.trim().equals("Zuhause", ignoreCase = true)

    /** The first place reminder in [input] outside [taken], for one of [places]. */
    fun findPlace(input: String, places: List<PlaceName>, taken: List<IntRange>): Found? {
        if (places.isEmpty()) return null
        // Longest names first, so "Arbeit Süd" wins over "Arbeit".
        val names = mutableListOf<Pair<String, String>>()
        for (p in places.sortedByDescending { it.name.length }) {
            val words = p.name.trim().split(' ', '\t', ' ').filter { it.isNotEmpty() }
            if (words.isEmpty()) continue
            names += words.joinToString(S) { Regex.escape(it) } to p.id
            if (isHome(p.name)) for (w in homeWords) names += w.split(' ').joinToString(S) { Regex.escape(it) } to p.id
        }
        val place = "(?:" + names.mapIndexed { i, n -> "(?<p$i>${n.first})" }.joinToString("|") + ")"
        val to = "(?:in${S}der|in|im|bei${S}der|beim|bei|auf${S}der|an${S}der|am|zur|zum|zu)"
        val from = "(?:von${S}der|von|vom|aus${S}der|aus${S}dem|aus|der|des)"
        val arrive = listOf(
            "wenn${S}ich$S(?:$to$S)?$place$S(?:bin|ankomme)",
            "(?:bei$S)?ankunft$S(?:$to$S)?$place",
        )
        val leave = listOf(
            "wenn${S}ich$S(?:(?:die|den|das)$S)?$place${S}verlasse",
            "beim${S}verlassen$S(?:$from$S)?$place",
            "wenn${S}ich$S(?:$from$S)?$place$S(?:losgehe|losfahre|weggehe|wegfahre)",
        )
        var best: Found? = null
        for ((patterns, on) in listOf(arrive to TaskReminder.ARRIVE, leave to TaskReminder.LEAVE)) for (pattern in patterns) {
            val regex = Regex("(?<![\\p{L}\\p{N}])$pattern$E", RegexOption.IGNORE_CASE)
            for (m in regex.findAll(input)) {
                val start = m.range.first
                val end = m.range.last + 1
                if (!free(start, end, taken)) continue
                val index = names.indices.first { m.groups["p$it"] != null }
                if (best == null || start < best.start) best = Found(start, end, TaskReminder.Place(names[index].second, on))
                break
            }
        }
        // "wenn ich nach Hause komme": arriving at "Zuhause".
        val home = places.firstOrNull { isHome(it.name) }
        val h = homeComing.find(input)
        if (home != null && h != null && free(h.range.first, h.range.last + 1, taken) && (best == null || h.range.first < best.start))
            best = Found(h.range.first, h.range.last + 1, TaskReminder.Place(home.id, TaskReminder.ARRIVE))
        return best
    }
}
