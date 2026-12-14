package dev.welles.notes.feature.ideas.data

import dev.welles.notes.core.data.CaptureTarget
import dev.welles.notes.core.data.LocalStore
import dev.welles.notes.core.data.jsonOf
import dev.welles.notes.core.model.CaptureContent
import dev.welles.notes.core.model.SyncTime
import kotlin.time.Clock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * Idea operations. Every write goes through [LocalStore] (raw JSON merge + outbox). A change of title or text also sets
 * `touchedAt`, so the list orders it at once; the server sets its own on arrival.
 */
class IdeaRepository(private val dao: IdeaDao, private val store: LocalStore, private val clock: Clock = Clock.System) {

    fun observeLiving(contextId: String): Flow<List<Idea>> = dao.observeLiving(contextId).map { l -> l.map { it.toModel() } }
    fun observeArchived(contextId: String): Flow<List<Idea>> = dao.observeArchived(contextId).map { l -> l.map { it.toModel() } }
    fun observe(id: String): Flow<Idea?> = dao.observe(id).map { e -> e?.takeIf { it.deletedAt == null }?.toModel() }
    suspend fun get(id: String): Idea? = dao.get(id)?.takeIf { it.deletedAt == null }?.toModel()

    /** A new idea from what was typed or said; null when there is nothing. */
    suspend fun create(contextId: String, text: String, title: String? = null): String? =
        newData(contextId, text, title)?.let { store.create(IDEA_TYPE, it) }

    fun newData(contextId: String, text: String, title: String? = null) = text.trim().takeIf { it.isNotEmpty() || !title.isNullOrBlank() }?.let {
        jsonOf(
            "contextId" to contextId,
            "title" to title?.trim()?.takeIf { t -> t.isNotEmpty() }?.take(MAX_TITLE),
            "content" to it,
            "state" to null,
            "icon" to null,
            "touchedAt" to SyncTime.now(clock),
        )
    }

    /** Title and text as edited; only what changed is written (nothing when nothing did). */
    suspend fun save(id: String, title: String, content: String) {
        val current = dao.get(id) ?: return
        val newTitle = title.trim().takeIf { it.isNotEmpty() }?.take(MAX_TITLE)
        val patch = buildMap<String, JsonElement> {
            if (newTitle != current.title) put("title", newTitle?.let(::JsonPrimitive) ?: JsonNull)
            if (content != current.content) put("content", JsonPrimitive(content))
            if (isNotEmpty()) put("touchedAt", JsonPrimitive(SyncTime.now(clock)))
        }
        // Saving an idea deleted elsewhere brings it back (an edit wins over a deletion).
        if (patch.isNotEmpty()) store.change(IDEA_TYPE, id, patch)
    }

    /** "Zur Idee …": a paragraph at the end. */
    suspend fun append(id: String, text: String) {
        val current = dao.get(id) ?: return
        val add = text.trim().takeIf { it.isNotEmpty() } ?: return
        val content = if (current.content.isBlank()) add else current.content.trimEnd() + "\n\n" + add
        store.change(IDEA_TYPE, id, mapOf("content" to JsonPrimitive(content), "touchedAt" to JsonPrimitive(SyncTime.now(clock))))
    }

    /** Archives ([IdeaStates]) or brings back (null). */
    suspend fun setState(id: String, state: String?) {
        val current = dao.get(id)?.takeIf { it.deletedAt == null } ?: return
        if (current.state != state) store.change(IDEA_TYPE, id, mapOf("state" to (state?.let(::JsonPrimitive) ?: JsonNull)))
    }

    suspend fun moveToContext(id: String, contextId: String) {
        val current = dao.get(id)?.takeIf { it.deletedAt == null } ?: return
        if (current.contextId != contextId) store.change(IDEA_TYPE, id, mapOf("contextId" to JsonPrimitive(contextId)))
    }

    suspend fun delete(id: String) = store.delete(IDEA_TYPE, id)
    suspend fun restore(id: String) = store.restore(IDEA_TYPE, id)

    /**
     * The living idea [query] means (for "Zur Idee …"): a title equal to it, else one containing it (or containing all
     * its words); several: the one touched last.
     */
    suspend fun find(query: String): Idea? {
        val q = query.trim().lowercase().takeIf { it.isNotEmpty() } ?: return null
        val all = dao.listAllLiving().map { it.toModel() }
        val words = q.split(Regex("\\s+"))
        return all.firstOrNull { it.displayTitle.lowercase() == q }
            ?: all.firstOrNull { it.displayTitle.lowercase().contains(q) }
            ?: all.firstOrNull { i -> words.all { i.displayTitle.lowercase().contains(it) } }
            ?: all.firstOrNull { i -> words.all { i.content.lowercase().contains(it) } }
    }

    companion object {
        const val MAX_TITLE = 500
    }
}

/** "Umwandeln in … Idee": the heading becomes the title, the text the idea. */
class IdeaCaptureTarget(private val repository: IdeaRepository) : CaptureTarget {
    override val key = "ideas"
    override val displayName = "Idee"
    override val entityType = IDEA_TYPE
    override suspend fun createData(content: CaptureContent, contextId: String) =
        repository.newData(contextId, content.text, content.title) ?: repository.newData(contextId, "Idee")!!
}
