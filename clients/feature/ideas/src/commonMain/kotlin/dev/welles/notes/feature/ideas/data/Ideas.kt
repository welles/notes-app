package dev.welles.notes.feature.ideas.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import dev.welles.notes.core.data.LocalEntityHandler
import dev.welles.notes.core.data.LocalRecord
import dev.welles.notes.core.data.asDeletedRecords
import dev.welles.notes.core.data.str
import dev.welles.notes.core.model.CaptureContent
import dev.welles.notes.core.model.ContextKind
import dev.welles.notes.core.model.NotesJson
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

const val IDEA_TYPE = "ideas.idea"

/** Ideen have their own contexts (`ideas.context`); the server seeds the same default id. */
val IdeasContextKind = ContextKind("ideas.context", "019a0000-0000-7000-8000-000000000201")

/**
 * What the server's AI still does with a new idea (`assist`): it ends each job itself, or when the text or title it
 * would change is edited. "title" it adds itself to every new idea without one.
 */
object IdeaAssist {
    /** Clean up dictation (filler words, slips), once, right after capture. */
    const val TIDY = "tidy"

    /** Move it to the context the AI guesses (captured without one). */
    const val CONTEXT = "context"
}

/**
 * A hint of the server's care at an idea (`suggestions`): only the server writes them; the app only dismisses one
 * ([IdeaRepository.dismiss]). Unknown types are kept and not shown.
 */
data class IdeaHint(val type: String, val ideaId: String?, val reason: String?, val dismissed: Boolean, val day: String?)

object IdeaHints {
    /** Belongs with the other idea: "Verknüpfen". */
    const val RELATED = "related"

    /** The same idea as the other: "Zusammenführen". */
    const val MERGE = "merge"

    /** Overtaken by the other: "Loslassen". */
    const val RELEASE = "release"

    /** The context's "Idee von früher" of [IdeaHint.day] (the widget, not shown at the idea). */
    const val REVISIT = "revisit"

    fun shown(type: String) = type == RELATED || type == MERGE || type == RELEASE

    /** Written on both ideas of a pair. */
    fun mirrored(type: String) = type == RELATED || type == MERGE

    fun of(rawData: String): List<IdeaHint> {
        // Most ideas have none: no parsing for them.
        if (!rawData.contains("\"suggestions\":[")) return emptyList()
        val list = runCatching { NotesJson.decodeFromString(JsonObject.serializer(), rawData)["suggestions"] as? JsonArray }.getOrNull() ?: return emptyList()
        return list.mapNotNull { item ->
            val o = item as? JsonObject ?: return@mapNotNull null
            val type = o.str("type") ?: return@mapNotNull null
            IdeaHint(type, o.str("ideaId"), o.str("reason"), (o["dismissed"] as? JsonPrimitive)?.booleanOrNull == true, o.str("day"))
        }
    }
}

/** The two ways an idea leaves the list for the archive. Any other `state` (a newer version) counts as living. */
object IdeaStates {
    const val IMPLEMENTED = "implemented"
    const val RELEASED = "released"

    fun archived(state: String?) = state == IMPLEMENTED || state == RELEASED

    fun label(state: String?) = when (state) {
        IMPLEMENTED -> "Umgesetzt"
        RELEASED -> "Losgelassen"
        else -> null
    }
}

/** An idea. Columns are a projection of [rawData] (full JSON incl. fields of newer versions). */
@Entity(tableName = "ideas_idea", indices = [Index("contextId", "deletedAt", "touchedAt")])
data class IdeaEntity(
    @PrimaryKey val id: String,
    val contextId: String,
    /** Null = none: shown from the first line of [content]. */
    val title: String?,
    /** Markdown. */
    val content: String,
    /** Null = lives; see [IdeaStates]. */
    val state: String?,
    /** SVG drawn by the server; null = none (yet). */
    val icon: String?,
    /** Last change of title or text (the server's; a local edit sets it until then). The list is ordered by it. */
    val touchedAt: String,
    val createdAt: String,
    val modifiedAt: String,
    val deletedAt: String?,
    val version: Long,
    val rawData: String,
)

@Dao
interface IdeaDao {
    @Query("SELECT * FROM ideas_idea WHERE deletedAt IS NOT NULL AND deletedAt >= :since")
    fun observeDeletedSince(since: String): Flow<List<IdeaEntity>>

    /** Living: no state or one this version does not know. */
    @Query(
        "SELECT * FROM ideas_idea WHERE contextId = :contextId AND deletedAt IS NULL " +
            "AND (state IS NULL OR state NOT IN ('implemented', 'released')) ORDER BY touchedAt DESC, id DESC",
    )
    fun observeLiving(contextId: String): Flow<List<IdeaEntity>>

    @Query(
        "SELECT * FROM ideas_idea WHERE contextId = :contextId AND deletedAt IS NULL " +
            "AND state IN ('implemented', 'released') ORDER BY touchedAt DESC, id DESC",
    )
    fun observeArchived(contextId: String): Flow<List<IdeaEntity>>

    @Query("SELECT * FROM ideas_idea WHERE deletedAt IS NULL AND (state IS NULL OR state NOT IN ('implemented', 'released')) ORDER BY touchedAt DESC, id DESC")
    suspend fun listAllLiving(): List<IdeaEntity>

    @Query(
        "SELECT * FROM ideas_idea WHERE contextId = :contextId AND deletedAt IS NULL " +
            "AND (state IS NULL OR state NOT IN ('implemented', 'released')) ORDER BY touchedAt DESC, id DESC",
    )
    suspend fun listLiving(contextId: String): List<IdeaEntity>

    @Query("SELECT * FROM ideas_idea WHERE deletedAt IS NULL ORDER BY touchedAt DESC, id DESC")
    fun observeAll(): Flow<List<IdeaEntity>>

    @Query("SELECT * FROM ideas_idea WHERE id = :id")
    suspend fun get(id: String): IdeaEntity?

    @Query("SELECT * FROM ideas_idea WHERE id = :id")
    fun observe(id: String): Flow<IdeaEntity?>

    @Upsert
    suspend fun upsert(entity: IdeaEntity)

    @Query("SELECT id FROM ideas_idea WHERE contextId = :contextId AND deletedAt IS NULL")
    suspend fun idsInContext(contextId: String): List<String>

    @Query("DELETE FROM ideas_idea WHERE id NOT IN (:keep)")
    suspend fun deleteAllExcept(keep: List<String>)
}

data class Idea(
    val id: String,
    val contextId: String,
    val title: String?,
    val content: String,
    val state: String?,
    val icon: String?,
    val touchedAt: String,
    /** What the server's care says about it ([IdeaHints]), dismissed ones included. */
    val hints: List<IdeaHint> = emptyList(),
) {
    /** The title, or the first line of the text without markup. */
    val displayTitle: String get() = title ?: IdeaText.firstLine(content)
    val archived: Boolean get() = IdeaStates.archived(state)
}

fun IdeaEntity.toModel() = Idea(id, contextId, title, content, state, icon, touchedAt, IdeaHints.of(rawData))

class IdeaHandler(private val dao: IdeaDao) : LocalEntityHandler {
    override val entityType = IDEA_TYPE
    override val contextScoped = true
    override val contextType = IdeasContextKind.type

    override fun deletedSince(since: String) = dao.observeDeletedSince(since).asDeletedRecords({ it.id }, { it.version }, { it.rawData })
    override suspend fun get(id: String) = dao.get(id)?.let {
        LocalRecord(it.id, it.version, it.deletedAt != null, NotesJson.decodeFromString(JsonObject.serializer(), it.rawData))
    }

    override suspend fun put(record: LocalRecord) {
        val d = record.data
        val modifiedAt = d.str("modifiedAt") ?: ""
        dao.upsert(
            IdeaEntity(
                id = record.id,
                contextId = d.str("contextId") ?: "",
                title = d.str("title")?.trim()?.takeIf { it.isNotEmpty() },
                content = d.str("content") ?: "",
                state = d.str("state"),
                icon = d.str("icon"),
                touchedAt = d.str("touchedAt") ?: modifiedAt,
                createdAt = d.str("createdAt") ?: "",
                modifiedAt = modifiedAt,
                deletedAt = if (record.deleted) d.str("deletedAt") ?: modifiedAt else null,
                version = record.version,
                rawData = NotesJson.encodeToString(JsonObject.serializer(), d),
            ),
        )
    }

    override suspend fun idsInContext(contextId: String) = dao.idsInContext(contextId)
    override suspend fun deleteAllExcept(keep: List<String>) = dao.deleteAllExcept(keep)

    /** "Umwandeln in …": the title becomes the heading, the text stays. */
    override fun export(data: JsonObject) = CaptureContent(data.str("title")?.takeIf { it.isNotBlank() }, data.str("content") ?: "")
}
