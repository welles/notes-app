package dev.welles.notes.feature.tasks

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.atTime
import kotlinx.datetime.minus
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * A reminder of a task (`reminders`, docs/task-reminders.md), as on the server (`TaskReminders.cs`). Wall-clock times of
 * this device; only Android notifies.
 */
sealed interface TaskReminder {
    val type: String

    /** "Datum & Uhrzeit": once, at [at] (minutes). */
    data class At(val at: LocalDateTime) : TaskReminder {
        override val type get() = "at"
    }

    /** "Am Tag der Aufgabe": at [time] on the task's day or [daysBefore] days before; rests without a day. */
    data class Due(val time: LocalTime, val daysBefore: Int = 0) : TaskReminder {
        override val type get() = "due"

        /** When it is due for a task on [due], null without a day. */
        fun on(due: LocalDate?): LocalDateTime? = due?.takeIf { it.toEpochDays() - daysBefore >= LocalDate(1, 1, 1).toEpochDays() }
            ?.minus(DatePeriod(days = daysBefore))?.atTime(time)
    }

    /** "Ort": on arriving at ([ARRIVE]) or leaving ([LEAVE]) a place (`tasks.place`). */
    data class Place(val placeId: String, val on: String) : TaskReminder {
        override val type get() = "place"
    }

    companion object {
        const val ARRIVE = "arrive"
        const val LEAVE = "leave"
    }
}

object TaskReminders {
    const val MAX_COUNT = 20
    const val MAX_DAYS_BEFORE = 365

    /** The reminders this version understands (unknown types and values left out). */
    fun read(element: JsonElement?): List<TaskReminder> = (element as? JsonArray).orEmpty().mapNotNull { readOne(it) }

    /** How many entries of [element] this version does not understand (kept when writing, they count to [MAX_COUNT]). */
    fun unknown(element: JsonElement?): Int = (element as? JsonArray)?.let { it.size - read(it).size } ?: 0

    private fun readOne(element: JsonElement): TaskReminder? {
        val o = element as? JsonObject ?: return null
        return when (string(o["type"])) {
            "at" -> parseAt(string(o["at"]))?.let { TaskReminder.At(it) }
            "due" -> {
                val time = parseTime(string(o["time"])) ?: return null
                val before = when (val d = o["daysBefore"]) {
                    null, is kotlinx.serialization.json.JsonNull -> 0
                    is JsonPrimitive -> if (d.isString) return null else d.content.toDoubleOrNull()?.takeIf { it >= 0 && it <= MAX_DAYS_BEFORE && it == kotlin.math.floor(it) }?.toInt() ?: return null
                    else -> return null
                }
                TaskReminder.Due(time, before)
            }
            "place" -> {
                val on = string(o["on"])?.takeIf { it == TaskReminder.ARRIVE || it == TaskReminder.LEAVE } ?: return null
                val id = string(o["placeId"])?.takeIf { UUID.matches(it) } ?: return null
                TaskReminder.Place(id.lowercase(), on)
            }
            else -> null
        }
    }

    /**
     * `reminders` for [known], keeping the entries of [previous] this version does not understand, and the unknown
     * fields of those it does (matched by what they mean); null when there are none.
     */
    fun toJson(known: List<TaskReminder>, previous: JsonElement? = null): JsonArray? {
        val list = mutableListOf<JsonElement>()
        val understood = mutableListOf<Pair<TaskReminder, JsonObject>>()
        for (e in (previous as? JsonArray).orEmpty()) {
            val r = readOne(e)
            if (r != null) understood += r to (e as JsonObject) else list += e
        }
        for (r in known) {
            val i = understood.indexOfFirst { it.first == r }
            val fresh = json(r)
            if (i < 0) {
                list += fresh
                continue
            }
            val merged = LinkedHashMap(understood.removeAt(i).second)
            merged.putAll(fresh)
            if (r is TaskReminder.Due && r.daysBefore == 0) merged.remove("daysBefore")
            list += JsonObject(merged)
        }
        return list.takeIf { it.isNotEmpty() }?.let(::JsonArray)
    }

    private fun json(r: TaskReminder): JsonObject = JsonObject(
        when (r) {
            is TaskReminder.At -> mapOf("type" to JsonPrimitive(r.type), "at" to JsonPrimitive(formatAt(r.at)))
            is TaskReminder.Due -> buildMap {
                put("type", JsonPrimitive(r.type))
                put("time", JsonPrimitive(formatTime(r.time)))
                if (r.daysBefore != 0) put("daysBefore", JsonPrimitive(r.daysBefore))
            }
            is TaskReminder.Place -> mapOf("type" to JsonPrimitive(r.type), "placeId" to JsonPrimitive(r.placeId), "on" to JsonPrimitive(r.on))
        },
    )

    /** When a time reminder comes for a task on [due] (null: a place, or a reminder on the day without a day). */
    fun time(r: TaskReminder, due: LocalDate?): LocalDateTime? = when (r) {
        is TaskReminder.At -> r.at
        is TaskReminder.Due -> r.on(due)
        is TaskReminder.Place -> null
    }

    /** A time reminder whose time has passed at [now]; places never pass. */
    fun isPast(r: TaskReminder, due: LocalDate?, now: LocalDateTime): Boolean = time(r, due)?.let { it < now } == true

    /** "Heute um 15:00", "Am Tag um 19:00", "1 Tag vorher um 18:00", "Ankunft: Arbeit" ([placeName] null: the place is gone). */
    fun label(r: TaskReminder, today: LocalDate, placeName: (String) -> String? = { null }): String = when (r) {
        is TaskReminder.At -> "${day(r.at.date, today)} um ${formatTime(r.at.time)}"
        is TaskReminder.Due -> if (r.daysBefore == 0) "Am Tag um ${formatTime(r.time)}"
            else "${r.daysBefore} ${if (r.daysBefore == 1) "Tag" else "Tage"} vorher um ${formatTime(r.time)}"
        is TaskReminder.Place -> "${if (r.on == TaskReminder.LEAVE) "Verlassen" else "Ankunft"}: ${placeName(r.placeId) ?: "Ort gelöscht"}"
    }

    private fun day(day: LocalDate, today: LocalDate): String = when (day.toEpochDays() - today.toEpochDays()) {
        0L -> "Heute"
        1L -> "Morgen"
        else -> if (day.year == today.year) "${two(day.day)}.${two(day.month.ordinal + 1)}." else "${two(day.day)}.${two(day.month.ordinal + 1)}.${day.year}"
    }

    fun formatTime(t: LocalTime) = "${two(t.hour)}:${two(t.minute)}"

    fun formatAt(at: LocalDateTime) = "${at.date}T${formatTime(at.time)}"

    /** `HH:mm`, strictly. */
    fun parseTime(text: String?): LocalTime? {
        val m = text?.let { TIME.matchEntire(it) } ?: return null
        val (h, min) = m.destructured
        return if (h.toInt() < 24 && min.toInt() < 60) LocalTime(h.toInt(), min.toInt()) else null
    }

    /** `yyyy-MM-ddTHH:mm`, strictly. */
    fun parseAt(text: String?): LocalDateTime? {
        if (text == null || text.length != 16 || text[10] != 'T') return null
        val date = TaskDates.parse(text.take(10))?.takeIf { Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}$").matches(text.take(10)) } ?: return null
        val time = parseTime(text.substring(11)) ?: return null
        return date.atTime(time)
    }

    private val TIME = Regex("^([0-9]{2}):([0-9]{2})$")
    private val UUID = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

    private fun two(n: Int) = n.toString().padStart(2, '0')

    private fun string(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeIf { it.isString }?.content
}
