package dev.welles.notes.feature.tasks.data

import dev.welles.notes.core.data.CaptureTarget
import dev.welles.notes.core.data.LocalStore
import dev.welles.notes.core.data.jsonOf
import dev.welles.notes.core.model.CaptureContent
import dev.welles.notes.core.model.SyncTime
import dev.welles.notes.feature.tasks.TaskInput
import dev.welles.notes.feature.tasks.TaskDates
import dev.welles.notes.feature.tasks.TaskRecurrence
import dev.welles.notes.feature.tasks.TaskReminder
import dev.welles.notes.feature.tasks.TaskReminders
import dev.welles.notes.feature.tasks.PlaceName
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import dev.welles.notes.core.model.NotesJson
import kotlin.math.abs
import kotlin.time.Clock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * What the editor changes at once. A field whose `…Changed` is false is left as it is, also if a sync changed it
 * meanwhile (the server's AI reading the quick entry, another device).
 */
data class TaskEdit(
    val title: String,
    val description: String?,
    val priority: Int?,
    val dueDate: LocalDate?,
    val dueDateChanged: Boolean = true,
    val titleChanged: Boolean = true,
    val priorityChanged: Boolean = true,
    /** The recurrence (null = none), only when [recurrenceChanged]. It needs a day. */
    val recurrence: TaskRecurrence? = null,
    val recurrenceChanged: Boolean = false,
    /** The reminders as the editor shows them, only when [remindersChanged]; ones this version does not understand stay. */
    val reminders: List<TaskReminder> = emptyList(),
    val remindersChanged: Boolean = false,
)

/**
 * A task ticked off ([TaskRepository.tick]): the day a recurring one moved to (null = done), and what it was before, for
 * undo.
 */
data class TaskTick(val id: String, val next: LocalDate?, val previousDue: String?, val previousLastDone: JsonElement, val previousRecurrence: JsonElement?)

/** Task operations. Every write goes through [LocalStore] (raw JSON merge + outbox). */
/** [places]: for the quick entry's place reminders ("wenn ich zuhause bin"); without it none are recognised. */
class TaskRepository(private val dao: TaskDao, private val store: LocalStore, private val clock: Clock = Clock.System, private val places: PlaceDao? = null) {

    fun open(contextId: String): Flow<List<Task>> = dao.observeOpen(contextId).map { l -> l.map { it.toModel() } }

    /** Open tasks plus [completedButShown] (ticked a moment ago, still struck through). */
    fun visible(contextId: String, completedButShown: Set<String>): Flow<List<Task>> =
        dao.observeVisible(contextId, completedButShown.toList()).map { l -> l.map { it.toModel() } }

    /** Completed tasks, newest first. */
    fun done(contextId: String): Flow<List<Task>> = dao.observeDone(contextId).map { l -> l.map { it.toModel() } }

    fun observe(id: String): Flow<Task?> = dao.observe(id).map { it?.takeIf { e -> e.deletedAt == null }?.toModel() }

    suspend fun get(id: String): Task? = dao.get(id)?.takeIf { it.deletedAt == null }?.toModel()
    suspend fun openTasks(contextId: String): List<Task> = dao.listOpen(contextId).map { it.toModel() }
    suspend fun allOpenTasks(): List<Task> = dao.listAllOpen().map { it.toModel() }

    /**
     * A new open task at the top of its context. Null if [title] is blank. [input]: typed into the quick entry, kept
     * for the server's AI (`inputPending`).
     */
    suspend fun create(contextId: String, title: String, priority: Int? = null, description: String? = null, dueDate: LocalDate? = null, input: String? = null, recurrence: TaskRecurrence? = null, reminders: List<TaskReminder> = emptyList()): String? {
        val data = newData(contextId, title, priority, description, dueDate, input, recurrence, reminders) ?: return null
        return store.create(TASK_TYPE, data)
    }

    /** The places the quick entry can name. */
    suspend fun placeNames(): List<PlaceName> = places?.all().orEmpty().map { PlaceName(it.id, it.name) }

    /** This device's wall-clock time, to the minute (a time already past today means tomorrow in the quick entry). */
    fun nowTime(): LocalTime = clock.now().toLocalDateTime(TimeZone.currentSystemDefault()).time.let { LocalTime(it.hour, it.minute) }

    /** From the quick entry: what [TaskInput] recognises in [input]; without a day in it, [dueDate]. */
    suspend fun capture(contextId: String, input: String, today: LocalDate, dueDate: LocalDate? = null): String? {
        val text = input.trim().take(MAX_INPUT)
        val parsed = TaskInput.parse(text, today, now = nowTime(), places = placeNames())
        return create(contextId, parsed.title, parsed.priority, dueDate = parsed.dueDate ?: dueDate, input = text, recurrence = parsed.recurrence, reminders = parsed.reminders)
    }

    suspend fun newData(contextId: String, title: String, priority: Int? = null, description: String? = null, dueDate: LocalDate? = null, input: String? = null, recurrence: TaskRecurrence? = null, reminders: List<TaskReminder> = emptyList()): JsonObject? {
        val clean = cleanTitle(title)
        if (clean.isEmpty()) return null
        return jsonOf(
            "contextId" to contextId,
            "title" to clean,
            "description" to description?.takeIf { it.isNotBlank() },
            "priority" to priority?.takeIf { it in PRIORITIES },
            "position" to (dao.minOpenPosition(contextId) ?: 1.0) - 1,
            "completedAt" to null,
            "icon" to null,
            // A day picked (in the editor, after the recurrence) wins over the recurrence's first one.
            "dueDate" to (dueDate ?: recurrence?.start)?.toString(),
        ).let { data -> if (recurrence == null) data else JsonObject(data + ("recurrence" to recurrence.toJson())) }
            .let { data -> TaskReminders.toJson(reminders)?.let { JsonObject(data + ("reminders" to it)) } ?: data }.let { data ->
            val typed = input?.takeIf { it.isNotBlank() } ?: return@let data
            JsonObject(data + ("input" to JsonPrimitive(typed)) + ("inputPending" to JsonPrimitive(true)))
        }
    }

    /** Only changed fields are written. A new title clears the icon: the server draws one for the new title. */
    suspend fun update(id: String, edit: TaskEdit) {
        val current = dao.get(id)?.takeIf { it.deletedAt == null } ?: return
        val title = cleanTitle(edit.title).ifEmpty { current.title }
        val description = edit.description?.takeIf { it.isNotBlank() }
        val priority = edit.priority?.takeIf { it in PRIORITIES }
        val patch = buildMap<String, JsonElement> {
            if (edit.titleChanged && title != current.title) {
                put("title", JsonPrimitive(title))
                if (current.icon != null) put("icon", JsonNull)
            }
            if (description != current.description) put("description", description?.let(::JsonPrimitive) ?: JsonNull)
            if (edit.priorityChanged && priority != current.priority) put("priority", priority?.let(::JsonPrimitive) ?: JsonNull)
            val due = edit.dueDate?.toString()
            if (edit.dueDateChanged && due != current.dueDate) put("dueDate", due?.let(::JsonPrimitive) ?: JsonNull)
            // A recurrence needs a day: without one it goes too.
            val raw = raw(current)
            val hasRecurrence = raw["recurrence"].let { it != null && it != JsonNull }
            if (edit.dueDateChanged && due == null && hasRecurrence) put("recurrence", JsonNull)
            // Compared with what is stored, also a rule this version cannot read ("Nie" removes it too).
            else if (edit.recurrenceChanged && (if (edit.dueDateChanged) due else current.dueDate) != null &&
                (if (edit.recurrence == null) hasRecurrence else edit.recurrence != TaskRecurrence.fromJson(raw["recurrence"])))
                put("recurrence", edit.recurrence?.toJson(raw["recurrence"] as? JsonObject) ?: JsonNull)
            // Compared with what is stored: only a real change is written.
            if (edit.remindersChanged && edit.reminders != TaskReminders.read(raw["reminders"]))
                put("reminders", TaskReminders.toJson(edit.reminders, raw["reminders"]) ?: JsonNull)
            // The user decided these: the AI must not change them any more.
            if (current.inputPending && isNotEmpty() && keys.any { it in DECIDED }) put("inputPending", JsonPrimitive(false))
        }
        if (patch.isNotEmpty()) store.change(TASK_TYPE, id, patch)
    }

    /**
     * Ticks a task off on [today]: a recurring one moves to its next day (and remembers [today] as last done), any other
     * (or one whose recurrence ends or is not understood) is completed, with lastDoneAt equal to completedAt if it repeats
     * (that is what finishing for good means to the server). Null if it is gone or already completed.
     */
    suspend fun tick(id: String, today: LocalDate): TaskTick? {
        val current = dao.get(id)?.takeIf { it.deletedAt == null && it.completedAt == null } ?: return null
        val raw = raw(current)
        val task = current.toModel()
        val now = JsonPrimitive(SyncTime.now(clock))
        val next = task.recurrence?.next(task.dueDate, today)
        val patch = buildMap<String, JsonElement> {
            if (next != null) {
                put("dueDate", JsonPrimitive(next.toString()))
                task.recurrence.remaining?.let { put("recurrence", task.recurrence.copy(remaining = it - 1).toJson(raw["recurrence"] as? JsonObject)) }
                if (current.inputPending) put("inputPending", JsonPrimitive(false))
            } else put("completedAt", now)
            if (task.repeats) put("lastDoneAt", now)
        }
        store.change(TASK_TYPE, id, patch)
        return TaskTick(id, next, current.dueDate, raw["lastDoneAt"] ?: JsonNull, raw["recurrence"])
    }

    /** Undoes [tick]: a recurring task back to its day, last done and times left; another reopened. */
    suspend fun undoTick(tick: TaskTick) {
        val current = dao.get(tick.id)?.takeIf { it.deletedAt == null } ?: return
        if (tick.next == null) {
            if (current.completedAt == null) return
            store.change(TASK_TYPE, tick.id, buildMap {
                put("completedAt", JsonNull)
                if (tick.previousRecurrence != null) put("lastDoneAt", tick.previousLastDone)
            })
            return
        }
        // Only while it is still where this tick put it: a later tick (or edit) is not undone with it.
        if (current.completedAt != null || current.dueDate != tick.next.toString()) return
        store.change(TASK_TYPE, tick.id, buildMap {
            put("dueDate", tick.previousDue?.let(::JsonPrimitive) ?: JsonNull)
            put("lastDoneAt", tick.previousLastDone)
            if (raw(current)["recurrence"] != tick.previousRecurrence) put("recurrence", tick.previousRecurrence ?: JsonNull)
        })
    }

    /** "Endgültig erledigen": a recurring task is done for good. The tick for undo ([undoTick]). */
    suspend fun finish(id: String): TaskTick? {
        val current = dao.get(id)?.takeIf { it.deletedAt == null && it.completedAt == null } ?: return null
        val raw = raw(current)
        val now = JsonPrimitive(SyncTime.now(clock))
        store.change(TASK_TYPE, id, mapOf("completedAt" to now, "lastDoneAt" to now))
        return TaskTick(id, null, current.dueDate, raw["lastDoneAt"] ?: JsonNull, raw["recurrence"] ?: JsonNull)
    }

    /** "Diesen Termin überspringen": to the next day without counting as done; the tick for undo, null if there is none. */
    suspend fun skip(id: String, today: LocalDate): TaskTick? {
        val current = dao.get(id)?.takeIf { it.deletedAt == null && it.completedAt == null } ?: return null
        val task = current.toModel()
        val next = task.recurrence?.nextSkipping(task.dueDate, today) ?: return null
        val raw = raw(current)
        store.change(TASK_TYPE, id, buildMap {
            put("dueDate", JsonPrimitive(next.toString()))
            // As any change of the day: the AI must not move it back.
            if (current.inputPending) put("inputPending", JsonPrimitive(false))
        })
        return TaskTick(id, next, current.dueDate, raw["lastDoneAt"] ?: JsonNull, raw["recurrence"])
    }

    private fun raw(e: TaskEntity): JsonObject = NotesJson.parseToJsonElement(e.rawData) as JsonObject

    /** Completes ([done]) or reopens a task. */
    suspend fun setCompleted(id: String, done: Boolean) {
        val current = dao.get(id)?.takeIf { it.deletedAt == null } ?: return
        if ((current.completedAt != null) == done) return
        store.change(TASK_TYPE, id, mapOf("completedAt" to if (done) JsonPrimitive(SyncTime.now(clock)) else JsonNull))
    }

    suspend fun delete(id: String) = store.delete(TASK_TYPE, id)
    suspend fun restore(id: String) = store.restore(TASK_TYPE, id)

    /** "Icon neu zeichnen": without an icon, the server draws a new one. */
    suspend fun redrawIcon(id: String) {
        if (dao.get(id)?.takeIf { it.deletedAt == null } == null) return
        store.change(TASK_TYPE, id, mapOf("icon" to JsonNull))
    }

    suspend fun moveToContext(id: String, contextId: String) {
        val current = dao.get(id)?.takeIf { it.deletedAt == null } ?: return
        if (current.contextId != contextId) store.change(TASK_TYPE, id, mapOf("contextId" to JsonPrimitive(contextId)))
    }

    /**
     * Manual order: moves a task between two open neighbours (midpoint of their positions). Renormalises all open
     * positions of the context in one batch when the gap becomes too small.
     */
    suspend fun place(id: String, after: String?, before: String?) {
        // Deleted meanwhile (e.g. by sync during the drag): a drop must not bring it back.
        val task = dao.get(id)?.takeIf { it.deletedAt == null } ?: return
        val list = dao.listOpen(task.contextId).filter { it.id != id }
        val a = after?.let { x -> list.firstOrNull { it.id == x } }
        val b = before?.let { x -> list.firstOrNull { it.id == x } }
        if (a != null && b != null && abs(b.position - a.position) < MIN_GAP) {
            val ordered = list.toMutableList().apply { add(indexOf(a) + 1, task) }
            store.batch {
                ordered.forEachIndexed { i, t ->
                    if (t.position != i.toDouble()) change(TASK_TYPE, t.id, mapOf("position" to JsonPrimitive(i.toDouble())))
                }
            }
            return
        }
        val position = when {
            a != null && b != null -> (a.position + b.position) / 2
            a != null -> a.position + 1
            b != null -> b.position - 1
            else -> return
        }
        if (position != task.position) store.change(TASK_TYPE, id, mapOf("position" to JsonPrimitive(position)))
    }

    companion object {
        private const val MIN_GAP = 1e-6

        /** The server takes at most this many characters. */
        const val MAX_TITLE = 500
        const val MAX_INPUT = 1000

        private val DECIDED = setOf("title", "priority", "dueDate", "recurrence", "reminders")

        /** One line, trimmed (titles are single-line), at most [MAX_TITLE] characters. */
        fun cleanTitle(title: String) = title.replace(Regex("\\s+"), " ").trim().take(MAX_TITLE).trim()
    }
}

/** Quick capture ("Neu" without the editor, share targets): the first line is the title, the rest the description. */
class TaskCaptureTarget(private val repository: TaskRepository) : CaptureTarget {
    override val key = "tasks"
    override val displayName = "Aufgabe"
    override val entityType = TASK_TYPE
    override suspend fun createData(content: CaptureContent, contextId: String): JsonObject {
        val lines = content.text.trim().lines()
        val description = if (content.title.isNullOrBlank()) lines.drop(1).joinToString("\n").trim() else content.text.trim()
        content.title?.takeIf { it.isNotBlank() }?.let { return repository.newData(contextId, it, description = description.ifBlank { null })!! }
        // Typed in one go like the quick entry: day and priority in the first line count.
        val typed = lines.first().trim().take(TaskRepository.MAX_INPUT)
        val parsed = TaskInput.parse(typed, TaskDates().today, now = repository.nowTime(), places = repository.placeNames())
        return repository.newData(contextId, parsed.title.ifBlank { "Aufgabe" }, parsed.priority, description.ifBlank { null }, parsed.dueDate,
            input = typed.takeIf { it.isNotBlank() }, recurrence = parsed.recurrence, reminders = parsed.reminders)!!
    }
}
