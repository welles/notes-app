package dev.welles.notes.core.data

import dev.welles.notes.core.model.ContextKind
import dev.welles.notes.core.model.Contexts
import dev.welles.notes.core.model.NotesJson
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

data class NotesContext(
    val id: String,
    val name: String,
    val color: String?,
    val position: Double,
    /** The kind's fixed default context ("Privat"): cannot be deleted. */
    val isDefault: Boolean = id == Contexts.DEFAULT_ID,
)

/** The context with [id], or the default context if it is missing (deleted elsewhere) or [id] is null. */
fun List<NotesContext>.resolve(id: String?): NotesContext? = id?.let { i -> firstOrNull { it.id == i } } ?: firstOrNull { it.isDefault }

/** Stores the contexts of one [kind] in the shared context table. */
class ContextHandler(private val dao: ContextDao, private val kind: ContextKind = ContextKind.Core) : LocalEntityHandler {
    override val entityType = kind.type
    override val contextScoped = false

    override fun deletedSince(since: String) = dao.observeDeletedSince(since).asDeletedRecords({ it.id }, { it.version }, { it.rawData })
    override suspend fun get(id: String) = dao.get(id)?.let {
        LocalRecord(it.id, it.version, it.deletedAt != null, NotesJson.decodeFromString(JsonObject.serializer(), it.rawData))
    }

    override suspend fun put(record: LocalRecord) {
        val d = record.data
        dao.upsert(
            ContextEntity(
                id = record.id,
                name = d.str("name") ?: "",
                color = d.str("color"),
                position = d.double("position"),
                createdAt = d.str("createdAt") ?: "",
                modifiedAt = d.str("modifiedAt") ?: "",
                deletedAt = if (record.deleted) d.str("deletedAt") ?: d.str("modifiedAt") ?: "" else null,
                version = record.version,
                rawData = NotesJson.encodeToString(JsonObject.serializer(), d),
            ),
        )
    }

    override suspend fun idsInContext(contextId: String) = emptyList<String>()
    override suspend fun deleteAllExcept(keep: List<String>) = dao.deleteAllExcept(keep + kind.defaultId)
}

/**
 * Contexts of one [kind] and the device's active context (device-local, never synchronized).
 * One kind per local database: the context table holds the rows of exactly this kind.
 */
class ContextRepository(
    private val dao: ContextDao,
    private val settings: LocalSettingsDao,
    private val store: LocalStore,
    val kind: ContextKind = ContextKind.Core,
) {
    val defaultId: String get() = kind.defaultId

    val contexts: Flow<List<NotesContext>> = dao.observeAll().map { list -> list.map { it.toModel() } }

    /** Null until the user picked one on first start. */
    val activeContextId: Flow<String?> = settings.observe(ACTIVE_KEY)

    /**
     * The active context, resolved against the list. If it was deleted elsewhere, falls back to the default context
     * (the UI shows a notice via [fallbackNotice]).
     */
    val active: Flow<NotesContext?> = combine(contexts, activeContextId) { list, id ->
        if (id == null) null else list.resolve(id)
    }

    val fallbackNotice: Flow<String?> = settings.observe(FALLBACK_NOTICE_KEY)

    /** The default context exists everywhere with its fixed id; created locally (not pushed) so offline first starts work. */
    suspend fun ensureDefaultContext() {
        if (dao.get(kind.defaultId) != null) return
        store.handler(kind.type).put(
            LocalRecord(
                kind.defaultId, 0, false,
                jsonOf(
                    "id" to kind.defaultId, "createdAt" to "2026-01-01T00:00:00.000Z", "modifiedAt" to "2026-01-01T00:00:00.000Z",
                    "deletedAt" to null, "version" to 0, "name" to kind.defaultName, "color" to Contexts.ACCENT_ORDER.first(), "position" to 0.0,
                ),
            ),
        )
    }

    suspend fun activeIdOrDefault(): String {
        val id = settings.get(ACTIVE_KEY) ?: return kind.defaultId
        return if (dao.get(id)?.deletedAt == null && dao.get(id) != null) id else kind.defaultId
    }

    suspend fun setActive(id: String) {
        settings.put(LocalSetting(ACTIVE_KEY, id))
        settings.remove(FALLBACK_NOTICE_KEY)
    }

    /** Called after sync: if the active context disappeared, switch to the default and leave a notice. */
    suspend fun checkActiveStillExists() {
        val id = settings.get(ACTIVE_KEY) ?: return
        val ctx = dao.get(id)
        if (ctx == null || ctx.deletedAt != null) {
            settings.put(LocalSetting(ACTIVE_KEY, kind.defaultId))
            settings.put(LocalSetting(FALLBACK_NOTICE_KEY, ctx?.name ?: "Kontext"))
        }
    }

    suspend fun dismissFallbackNotice() = settings.remove(FALLBACK_NOTICE_KEY)

    /** A new context gets the next free accent colour unless one is given. */
    suspend fun create(name: String, color: String? = null): String {
        val live = dao.all().filter { it.deletedAt == null }
        val position = (live.maxOfOrNull { it.position } ?: 0.0) + 1
        val chosen = color ?: Contexts.nextColor(live.map { it.color })
        return store.create(kind.type, jsonOf("name" to name.trim(), "color" to chosen, "position" to position))
    }

    /** Brings back a deleted context (undo). */
    suspend fun restore(id: String) = store.restore(kind.type, id)

    suspend fun rename(id: String, name: String) = store.change(kind.type, id, mapOf("name" to JsonPrimitive(name.trim())))
    suspend fun setColor(id: String, color: String?) = store.change(kind.type, id, mapOf("color" to color.toJson()))
    suspend fun setPosition(id: String, position: Double) = store.change(kind.type, id, mapOf("position" to JsonPrimitive(position)))

    /** Handlers whose entities live in contexts of this kind. */
    val scopedHandlers: List<LocalEntityHandler> get() = store.handlers.filter { it.contextType == kind.type }

    /** All non-deleted entities of all modules in a context. */
    suspend fun countIn(id: String): Int = scopedHandlers.sumOf { it.idsInContext(id).size }

    suspend fun canDelete(id: String): Boolean = id != kind.defaultId && countIn(id) == 0

    /** Deletes an empty, non-default context. Returns false otherwise. */
    suspend fun delete(id: String): Boolean {
        if (!canDelete(id)) return false
        store.delete(kind.type, id)
        if (settings.get(ACTIVE_KEY) == id) setActive(kind.defaultId)
        return true
    }

    private fun ContextEntity.toModel() = NotesContext(id, name, color, position, isDefault = id == kind.defaultId)

    companion object {
        const val ACTIVE_KEY = "activeContextId"
        const val FALLBACK_NOTICE_KEY = "activeContextFallback"
    }
}
