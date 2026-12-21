package dev.welles.notes.feature.checklists.data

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
import dev.welles.notes.core.model.ContextKind
import dev.welles.notes.core.model.NotesJson
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonObject

const val TEMPLATE_TYPE = "checklists.template"
const val RUN_TYPE = "checklists.run"
const val SECTION_TYPE = "checklists.section"
const val ITEM_TYPE = "checklists.item"
const val ICON_TYPE = "checklists.icon"

/** Checklisten have their own contexts (`checklists.context`); the server seeds the same default id. */
val ChecklistsContextKind = ContextKind("checklists.context", "019a0000-0000-7000-8000-000000000301")

const val MAX_TITLE = 500
const val MAX_NOTE = 10_000

/** States of a point of a run. Any other value (a newer version) counts as open. */
object ChecklistStates {
    const val DONE = "done"

    /** "Nicht zutreffend": does not apply this time; counts as ticked off. */
    const val SKIPPED = "skipped"

    fun checked(state: String?) = state == DONE || state == SKIPPED

    /** The state as this version shows it (unknown = open, null). */
    fun known(state: String?): String? = state.takeIf { checked(it) }
}

private fun raw(d: JsonObject) = NotesJson.encodeToString(JsonObject.serializer(), d)
private fun parse(raw: String) = NotesJson.decodeFromString(JsonObject.serializer(), raw)
private fun deletedAt(record: LocalRecord, d: JsonObject) = if (record.deleted) d.str("deletedAt") ?: d.str("modifiedAt") ?: "" else null

// ---- Templates ------------------------------------------------------------------------------------------------------

/** A template (`checklists.template`). Columns are a projection of [rawData] (full JSON incl. fields of newer versions). */
@Entity(tableName = "checklists_template", indices = [Index("contextId", "deletedAt")])
data class TemplateEntity(
    @PrimaryKey val id: String,
    val contextId: String,
    val title: String,
    val icon: String?,
    val position: Double,
    val createdAt: String,
    val modifiedAt: String,
    val deletedAt: String?,
    val version: Long,
    val rawData: String,
)

@Dao
interface TemplateDao {
    @Query("SELECT * FROM checklists_template WHERE contextId = :contextId AND deletedAt IS NULL ORDER BY position, createdAt")
    fun observeIn(contextId: String): Flow<List<TemplateEntity>>

    @Query("SELECT * FROM checklists_template WHERE contextId = :contextId AND deletedAt IS NULL ORDER BY position, createdAt")
    suspend fun listIn(contextId: String): List<TemplateEntity>

    @Query("SELECT * FROM checklists_template WHERE id = :id")
    fun observe(id: String): Flow<TemplateEntity?>

    @Query("SELECT * FROM checklists_template WHERE id = :id")
    suspend fun get(id: String): TemplateEntity?

    @Query("SELECT * FROM checklists_template WHERE deletedAt IS NOT NULL AND deletedAt >= :since")
    fun observeDeletedSince(since: String): Flow<List<TemplateEntity>>

    @Upsert
    suspend fun upsert(entity: TemplateEntity)

    @Query("SELECT id FROM checklists_template WHERE contextId = :contextId AND deletedAt IS NULL")
    suspend fun idsInContext(contextId: String): List<String>

    @Query("DELETE FROM checklists_template WHERE id NOT IN (:keep)")
    suspend fun deleteAllExcept(keep: List<String>)
}

class TemplateHandler(private val dao: TemplateDao) : LocalEntityHandler {
    override val entityType = TEMPLATE_TYPE
    override val contextScoped = true
    override val contextType = ChecklistsContextKind.type

    override fun deletedSince(since: String) = dao.observeDeletedSince(since).asDeletedRecords({ it.id }, { it.version }, { it.rawData })
    override suspend fun get(id: String) = dao.get(id)?.let { LocalRecord(it.id, it.version, it.deletedAt != null, parse(it.rawData)) }

    override suspend fun put(record: LocalRecord) {
        val d = record.data
        dao.upsert(
            TemplateEntity(
                id = record.id, contextId = d.str("contextId") ?: "", title = d.str("title") ?: "", icon = d.str("icon"),
                position = d.double("position"), createdAt = d.str("createdAt") ?: "", modifiedAt = d.str("modifiedAt") ?: "",
                deletedAt = deletedAt(record, d), version = record.version, rawData = raw(d),
            ),
        )
    }

    override suspend fun idsInContext(contextId: String) = dao.idsInContext(contextId)
    override suspend fun deleteAllExcept(keep: List<String>) = dao.deleteAllExcept(keep)
}

// ---- Runs -----------------------------------------------------------------------------------------------------------

/** A run (`checklists.run`): a copy of a template (or empty) to tick off. Closing it deletes it. */
@Entity(tableName = "checklists_run", indices = [Index("contextId", "deletedAt")])
data class RunEntity(
    @PrimaryKey val id: String,
    val contextId: String,
    val templateId: String?,
    val title: String,
    val icon: String?,
    val createdAt: String,
    val modifiedAt: String,
    val deletedAt: String?,
    val version: Long,
    val rawData: String,
)

/** How many points of a run are ticked off of how many. */
data class RunCount(val runId: String, val checked: Int, val total: Int)

@Dao
interface RunDao {
    @Query("SELECT * FROM checklists_run WHERE contextId = :contextId AND deletedAt IS NULL ORDER BY createdAt DESC, id DESC")
    fun observeIn(contextId: String): Flow<List<RunEntity>>

    @Query("SELECT * FROM checklists_run WHERE deletedAt IS NULL ORDER BY createdAt DESC, id DESC")
    fun observeAll(): Flow<List<RunEntity>>

    @Query("SELECT * FROM checklists_run WHERE id = :id")
    fun observe(id: String): Flow<RunEntity?>

    @Query("SELECT * FROM checklists_run WHERE id = :id")
    suspend fun get(id: String): RunEntity?

    @Query(
        "SELECT runId, SUM(CASE WHEN state IN ('done', 'skipped') THEN 1 ELSE 0 END) AS checked, COUNT(*) AS total " +
            "FROM checklists_item WHERE runId IS NOT NULL AND deletedAt IS NULL GROUP BY runId",
    )
    fun observeCounts(): Flow<List<RunCount>>

    @Query("SELECT * FROM checklists_run WHERE deletedAt IS NOT NULL AND deletedAt >= :since")
    fun observeDeletedSince(since: String): Flow<List<RunEntity>>

    @Upsert
    suspend fun upsert(entity: RunEntity)

    @Query("SELECT id FROM checklists_run WHERE contextId = :contextId AND deletedAt IS NULL")
    suspend fun idsInContext(contextId: String): List<String>

    @Query("DELETE FROM checklists_run WHERE id NOT IN (:keep)")
    suspend fun deleteAllExcept(keep: List<String>)
}

class RunHandler(private val dao: RunDao) : LocalEntityHandler {
    override val entityType = RUN_TYPE
    override val contextScoped = true
    override val contextType = ChecklistsContextKind.type

    override fun deletedSince(since: String) = dao.observeDeletedSince(since).asDeletedRecords({ it.id }, { it.version }, { it.rawData })
    override suspend fun get(id: String) = dao.get(id)?.let { LocalRecord(it.id, it.version, it.deletedAt != null, parse(it.rawData)) }

    override suspend fun put(record: LocalRecord) {
        val d = record.data
        dao.upsert(
            RunEntity(
                id = record.id, contextId = d.str("contextId") ?: "", templateId = d.str("templateId"), title = d.str("title") ?: "",
                icon = d.str("icon"), createdAt = d.str("createdAt") ?: "", modifiedAt = d.str("modifiedAt") ?: "",
                deletedAt = deletedAt(record, d), version = record.version, rawData = raw(d),
            ),
        )
    }

    override suspend fun idsInContext(contextId: String) = dao.idsInContext(contextId)
    override suspend fun deleteAllExcept(keep: List<String>) = dao.deleteAllExcept(keep)
}

// ---- Sections -------------------------------------------------------------------------------------------------------

/** A section of a template or run (exactly one of [templateId], [runId]). Not context-scoped. */
@Entity(tableName = "checklists_section", indices = [Index("templateId"), Index("runId")])
data class SectionEntity(
    @PrimaryKey val id: String,
    val templateId: String?,
    val runId: String?,
    val templateSectionId: String?,
    val title: String,
    val position: Double,
    val createdAt: String,
    val modifiedAt: String,
    val deletedAt: String?,
    val version: Long,
    val rawData: String,
)

@Dao
interface SectionDao {
    /** Sections of all runs (deleted ones included: a deletion changes the list). */
    @Query("SELECT id, modifiedAt, version FROM checklists_section WHERE runId IS NOT NULL")
    fun observeOfRuns(): Flow<List<RowStamp>>

    @Query("SELECT * FROM checklists_section WHERE templateId = :templateId AND deletedAt IS NULL")
    fun observeOfTemplate(templateId: String): Flow<List<SectionEntity>>

    @Query("SELECT * FROM checklists_section WHERE runId = :runId AND deletedAt IS NULL")
    fun observeOfRun(runId: String): Flow<List<SectionEntity>>

    @Query("SELECT * FROM checklists_section WHERE templateId = :templateId AND deletedAt IS NULL")
    suspend fun listOfTemplate(templateId: String): List<SectionEntity>

    @Query("SELECT * FROM checklists_section WHERE runId = :runId AND deletedAt IS NULL")
    suspend fun listOfRun(runId: String): List<SectionEntity>

    @Query("SELECT * FROM checklists_section WHERE id = :id")
    suspend fun get(id: String): SectionEntity?

    @Upsert
    suspend fun upsert(entity: SectionEntity)

    @Query("DELETE FROM checklists_section WHERE id NOT IN (:keep)")
    suspend fun deleteAllExcept(keep: List<String>)
}

class SectionHandler(private val dao: SectionDao) : LocalEntityHandler {
    override val entityType = SECTION_TYPE
    override val contextScoped = false

    override suspend fun get(id: String) = dao.get(id)?.let { LocalRecord(it.id, it.version, it.deletedAt != null, parse(it.rawData)) }

    override suspend fun put(record: LocalRecord) {
        val d = record.data
        dao.upsert(
            SectionEntity(
                id = record.id, templateId = d.str("templateId"), runId = d.str("runId"), templateSectionId = d.str("templateSectionId"),
                title = d.str("title") ?: "", position = d.double("position"), createdAt = d.str("createdAt") ?: "",
                modifiedAt = d.str("modifiedAt") ?: "", deletedAt = deletedAt(record, d), version = record.version, rawData = raw(d),
            ),
        )
    }

    override suspend fun idsInContext(contextId: String) = emptyList<String>()
    override suspend fun deleteAllExcept(keep: List<String>) = dao.deleteAllExcept(keep)
}

// ---- Points ---------------------------------------------------------------------------------------------------------

/** A point of a template or run (exactly one of [templateId], [runId]); only points of a run are ticked off. */
@Entity(tableName = "checklists_item", indices = [Index("templateId"), Index("runId")])
data class ItemEntity(
    @PrimaryKey val id: String,
    val templateId: String?,
    val runId: String?,
    val sectionId: String?,
    val templateItemId: String?,
    val title: String,
    val note: String?,
    val position: Double,
    /** Null = open; see [ChecklistStates]. */
    val state: String?,
    val checkedAt: String?,
    val createdAt: String,
    val modifiedAt: String,
    val deletedAt: String?,
    val version: Long,
    val rawData: String,
)

@Dao
interface ItemDao {
    /** Points of all runs (deleted ones included: a deletion changes the list). */
    @Query("SELECT id, modifiedAt, version FROM checklists_item WHERE runId IS NOT NULL")
    fun observeOfRuns(): Flow<List<RowStamp>>

    @Query("SELECT * FROM checklists_item WHERE templateId = :templateId AND deletedAt IS NULL")
    fun observeOfTemplate(templateId: String): Flow<List<ItemEntity>>

    @Query("SELECT * FROM checklists_item WHERE runId = :runId AND deletedAt IS NULL")
    fun observeOfRun(runId: String): Flow<List<ItemEntity>>

    @Query("SELECT * FROM checklists_item WHERE templateId = :templateId AND deletedAt IS NULL")
    suspend fun listOfTemplate(templateId: String): List<ItemEntity>

    @Query("SELECT * FROM checklists_item WHERE runId = :runId AND deletedAt IS NULL")
    suspend fun listOfRun(runId: String): List<ItemEntity>

    @Query("SELECT * FROM checklists_item WHERE id = :id")
    suspend fun get(id: String): ItemEntity?

    @Upsert
    suspend fun upsert(entity: ItemEntity)

    @Query("DELETE FROM checklists_item WHERE id NOT IN (:keep)")
    suspend fun deleteAllExcept(keep: List<String>)
}

class ItemHandler(private val dao: ItemDao) : LocalEntityHandler {
    override val entityType = ITEM_TYPE
    override val contextScoped = false

    override suspend fun get(id: String) = dao.get(id)?.let { LocalRecord(it.id, it.version, it.deletedAt != null, parse(it.rawData)) }

    override suspend fun put(record: LocalRecord) {
        val d = record.data
        dao.upsert(
            ItemEntity(
                id = record.id, templateId = d.str("templateId"), runId = d.str("runId"), sectionId = d.str("sectionId"),
                templateItemId = d.str("templateItemId"), title = d.str("title") ?: "", note = d.str("note")?.takeIf { it.isNotBlank() },
                position = d.double("position"), state = d.str("state"), checkedAt = d.str("checkedAt"), createdAt = d.str("createdAt") ?: "",
                modifiedAt = d.str("modifiedAt") ?: "", deletedAt = deletedAt(record, d), version = record.version, rawData = raw(d),
            ),
        )
    }

    override suspend fun idsInContext(contextId: String) = emptyList<String>()
    override suspend fun deleteAllExcept(keep: List<String>) = dao.deleteAllExcept(keep)
}

// ---- Icons of texts -------------------------------------------------------------------------------------------------

/** The icon of a text of sections and points (`checklists.icon`); its id is [ChecklistText.iconId] of the text. */
@Entity(tableName = "checklists_icon")
data class IconEntity(
    @PrimaryKey val id: String,
    val text: String,
    val icon: String?,
    val createdAt: String,
    val modifiedAt: String,
    val deletedAt: String?,
    val version: Long,
    val rawData: String,
)

/** Which row changed when (id, time of change, version): enough to notice a change, without the rest of the row. */
data class RowStamp(val id: String, val modifiedAt: String, val version: Long)

/** Id and drawing of an icon (no other columns: the list of all of them is read often). */
data class IconRow(val id: String, val icon: String)

@Dao
interface IconDao {
    @Query("SELECT id, icon FROM checklists_icon WHERE deletedAt IS NULL AND icon IS NOT NULL")
    fun observeDrawn(): Flow<List<IconRow>>

    @Query("SELECT * FROM checklists_icon WHERE id = :id")
    suspend fun get(id: String): IconEntity?

    @Upsert
    suspend fun upsert(entity: IconEntity)

    @Query("DELETE FROM checklists_icon WHERE id NOT IN (:keep)")
    suspend fun deleteAllExcept(keep: List<String>)
}

class IconHandler(private val dao: IconDao) : LocalEntityHandler {
    override val entityType = ICON_TYPE
    override val contextScoped = false

    override suspend fun get(id: String) = dao.get(id)?.let { LocalRecord(it.id, it.version, it.deletedAt != null, parse(it.rawData)) }

    override suspend fun put(record: LocalRecord) {
        val d = record.data
        dao.upsert(
            IconEntity(
                id = record.id, text = d.str("text") ?: "", icon = d.str("icon"), createdAt = d.str("createdAt") ?: "",
                modifiedAt = d.str("modifiedAt") ?: "", deletedAt = deletedAt(record, d), version = record.version, rawData = raw(d),
            ),
        )
    }

    override suspend fun idsInContext(contextId: String) = emptyList<String>()
    override suspend fun deleteAllExcept(keep: List<String>) = dao.deleteAllExcept(keep)
}
