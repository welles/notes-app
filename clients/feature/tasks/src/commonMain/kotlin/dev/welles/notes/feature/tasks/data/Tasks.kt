package dev.welles.notes.feature.tasks.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import dev.welles.notes.core.data.LocalEntityHandler
import dev.welles.notes.core.data.LocalRecord
import dev.welles.notes.core.data.asDeletedRecords
import dev.welles.notes.core.data.double
import dev.welles.notes.core.data.str
import dev.welles.notes.core.model.CaptureContent
import dev.welles.notes.core.model.ContextKind
import dev.welles.notes.core.model.NotesJson
import dev.welles.notes.feature.tasks.TaskDates
import dev.welles.notes.feature.tasks.TaskRecurrence
import dev.welles.notes.feature.tasks.TaskReminder
import dev.welles.notes.feature.tasks.TaskReminders
import kotlinx.coroutines.flow.Flow
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

const val TASK_TYPE = "tasks.task"

/** Aufgaben have their own contexts (`tasks.context`); the server seeds the same default id. */
val TasksContextKind = ContextKind("tasks.context", "019a0000-0000-7000-8000-000000000101")

/** A task. Columns are a projection of [rawData] (full JSON incl. fields of newer versions). */
@Entity(tableName = "tasks_task", indices = [Index("contextId", "deletedAt")])
data class TaskEntity(
    @PrimaryKey val id: String,
    val contextId: String,
    val title: String,
    /** Markdown. */
    val description: String?,
    /** 1 (highest) to 3; null = none. Other values (a newer version) count as none here and stay in [rawData]. */
    val priority: Int?,
    val position: Double,
    /** Null = open. */
    val completedAt: String?,
    /** SVG drawn by the server; null = none (yet). */
    val icon: String?,
    /** Planned day, `yyyy-MM-dd`; null = none. */
    @ColumnInfo(defaultValue = "NULL") val dueDate: String? = null,
    /** What was typed into the quick entry ([dev.welles.notes.feature.tasks.TaskInput]); null = made otherwise. */
    @ColumnInfo(defaultValue = "NULL") val input: String? = null,
    /** [input] still waits for the server's AI (it may still change title, priority, day). */
    @ColumnInfo(defaultValue = "0") val inputPending: Boolean = false,
    val createdAt: String,
    val modifiedAt: String,
    val deletedAt: String?,
    val version: Long,
    val rawData: String,
)

@Dao
interface TaskDao {
    @Query("SELECT * FROM tasks_task WHERE deletedAt IS NOT NULL AND deletedAt >= :since")
    fun observeDeletedSince(since: String): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks_task WHERE contextId = :contextId AND deletedAt IS NULL AND completedAt IS NULL")
    fun observeOpen(contextId: String): Flow<List<TaskEntity>>

    /** Open tasks plus [ids] (completed a moment ago and still shown). */
    @Query("SELECT * FROM tasks_task WHERE contextId = :contextId AND deletedAt IS NULL AND (completedAt IS NULL OR id IN (:ids))")
    fun observeVisible(contextId: String, ids: List<String>): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks_task WHERE contextId = :contextId AND deletedAt IS NULL AND completedAt IS NOT NULL ORDER BY completedAt DESC, id DESC")
    fun observeDone(contextId: String): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks_task WHERE contextId = :contextId AND deletedAt IS NULL AND completedAt IS NULL ORDER BY position, createdAt, id")
    suspend fun listOpen(contextId: String): List<TaskEntity>

    @Query("SELECT * FROM tasks_task WHERE deletedAt IS NULL AND completedAt IS NULL ORDER BY position, createdAt, id")
    suspend fun listAllOpen(): List<TaskEntity>

    @Query("SELECT * FROM tasks_task WHERE deletedAt IS NULL AND completedAt IS NULL ORDER BY position, createdAt, id")
    fun observeAllOpen(): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks_task WHERE id = :id")
    suspend fun get(id: String): TaskEntity?

    @Query("SELECT * FROM tasks_task WHERE id = :id")
    fun observe(id: String): Flow<TaskEntity?>

    @Upsert
    suspend fun upsert(entity: TaskEntity)

    @Query("SELECT id FROM tasks_task WHERE contextId = :contextId AND deletedAt IS NULL")
    suspend fun idsInContext(contextId: String): List<String>

    @Query("DELETE FROM tasks_task WHERE id NOT IN (:keep)")
    suspend fun deleteAllExcept(keep: List<String>)

    @Query("SELECT MIN(position) FROM tasks_task WHERE contextId = :contextId AND deletedAt IS NULL AND completedAt IS NULL")
    suspend fun minOpenPosition(contextId: String): Double?

    /** Emits on every change of the table (used to refresh widgets). */
    @Query("SELECT COUNT(*) || ':' || COALESCE(MAX(modifiedAt), '') || ':' || COALESCE(SUM(version), 0) FROM tasks_task")
    fun observeChangeMarker(): Flow<String>
}

data class Task(
    val id: String,
    val contextId: String,
    val title: String,
    val description: String?,
    val priority: Int?,
    val position: Double,
    val completedAt: String?,
    val icon: String?,
    val createdAt: String,
    /** Planned day (a past one counts as today, see [TaskDates]); null = none. */
    val dueDate: LocalDate? = null,
    /** As typed into the quick entry; null = made otherwise. */
    val input: String? = null,
    /** The server's AI has not looked at [input] yet. */
    val inputPending: Boolean = false,
    /** Has a `recurrence` (also one this version does not understand: then [recurrence] is null). */
    val repeats: Boolean = false,
    /** The recurrence, if of a shape this version reads. */
    val recurrence: TaskRecurrence? = null,
    /** When it was last ticked off (or finished), ISO; null = never. */
    val lastDoneAt: String? = null,
    /** Reminders this version understands (see [TaskReminders]). */
    val reminders: List<TaskReminder> = emptyList(),
    /** Entries of `reminders` this version does not understand (kept; they count to the limit). */
    val remindersUnknown: Int = 0,
) {
    val completed: Boolean get() = completedAt != null
}

fun TaskEntity.toModel(): Task {
    // Recurrence, last done and reminders live in the raw JSON only (no columns of their own).
    val raw = runCatching { NotesJson.parseToJsonElement(rawData) as? JsonObject }.getOrNull()
    val recurrence = raw?.get("recurrence")?.takeIf { it != JsonNull }
    return Task(
        id, contextId, title, description, priority, position, completedAt, icon, createdAt, TaskDates.parse(dueDate), input, inputPending,
        repeats = recurrence != null, recurrence = TaskRecurrence.fromJson(recurrence), lastDoneAt = raw?.str("lastDoneAt"),
        reminders = TaskReminders.read(raw?.get("reminders")), remindersUnknown = TaskReminders.unknown(raw?.get("reminders")),
    )
}

/** Priorities a task can have; anything else reads as none. */
val PRIORITIES = 1..3

class TaskHandler(private val dao: TaskDao) : LocalEntityHandler {
    override val entityType = TASK_TYPE
    override val contextScoped = true
    override val contextType = TasksContextKind.type

    override fun deletedSince(since: String) = dao.observeDeletedSince(since).asDeletedRecords({ it.id }, { it.version }, { it.rawData })
    override suspend fun get(id: String) = dao.get(id)?.let {
        LocalRecord(it.id, it.version, it.deletedAt != null, NotesJson.decodeFromString(JsonObject.serializer(), it.rawData))
    }

    override suspend fun put(record: LocalRecord) {
        val d = record.data
        dao.upsert(
            TaskEntity(
                id = record.id,
                contextId = d.str("contextId") ?: "",
                title = d.str("title") ?: "",
                description = d.str("description"),
                priority = (d["priority"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull?.takeIf { it in PRIORITIES },
                position = d.double("position"),
                completedAt = d.str("completedAt"),
                icon = d.str("icon"),
                dueDate = TaskDates.parse(d.str("dueDate"))?.toString(),
                input = d.str("input")?.takeIf { it.isNotBlank() },
                inputPending = !d.str("input").isNullOrBlank() && (d["inputPending"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull == true,
                createdAt = d.str("createdAt") ?: "",
                modifiedAt = d.str("modifiedAt") ?: "",
                deletedAt = if (record.deleted) d.str("deletedAt") ?: d.str("modifiedAt") ?: "" else null,
                version = record.version,
                rawData = NotesJson.encodeToString(JsonObject.serializer(), d),
            ),
        )
    }

    override suspend fun idsInContext(contextId: String) = dao.idsInContext(contextId)
    override suspend fun deleteAllExcept(keep: List<String>) = dao.deleteAllExcept(keep)
    override fun export(data: JsonObject) = CaptureContent(data.str("title"), data.str("description") ?: "")
}
