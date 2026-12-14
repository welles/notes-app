package dev.welles.notes.feature.ideas.data

import dev.welles.notes.core.data.CaptureTarget
import dev.welles.notes.core.data.LocalStore
import dev.welles.notes.core.data.jsonOf
import dev.welles.notes.core.data.str
import dev.welles.notes.core.model.CaptureContent
import dev.welles.notes.core.model.NotesJson
import dev.welles.notes.core.model.SyncTime
import kotlin.time.Clock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Idea operations. Every write goes through [LocalStore] (raw JSON merge + outbox). A change of title or text also sets
 * `touchedAt`, so the list orders it at once; the server sets its own on arrival.
 */
class IdeaRepository(private val dao: IdeaDao, private val store: LocalStore, private val clock: Clock = Clock.System) {

    fun observeLiving(contextId: String): Flow<List<Idea>> = dao.observeLiving(contextId).map { l -> l.map { it.toModel() } }
    fun observeArchived(contextId: String): Flow<List<Idea>> = dao.observeArchived(contextId).map { l -> l.map { it.toModel() } }
    /** All ideas not deleted, living and archived (for links between them). */
    fun observeAll(): Flow<List<Idea>> = dao.observeAll().map { l -> l.map { it.toModel() } }
    fun observe(id: String): Flow<Idea?> = dao.observe(id).map { e -> e?.takeIf { it.deletedAt == null }?.toModel() }
    suspend fun get(id: String): Idea? = dao.get(id)?.takeIf { it.deletedAt == null }?.toModel()

    /** A new idea from what was typed or said; null when there is nothing. [assist]: jobs for the server's AI ([IdeaAssist]). */
    suspend fun create(contextId: String, text: String, title: String? = null, assist: List<String> = emptyList()): String? =
        newData(contextId, text, title, assist)?.let { store.create(IDEA_TYPE, it) }

    fun newData(contextId: String, text: String, title: String? = null, assist: List<String> = emptyList()) =
        text.trim().takeIf { it.isNotEmpty() || !title.isNullOrBlank() }?.let {
            jsonOf(
                "contextId" to contextId,
                "title" to title?.trim()?.takeIf { t -> t.isNotEmpty() }?.take(MAX_TITLE),
                "content" to it.take(MAX_CONTENT),
                "state" to null,
                "icon" to null,
                "touchedAt" to SyncTime.now(clock),
            ).let { data -> if (assist.isEmpty()) data else JsonObject(data + ("assist" to JsonArray(assist.distinct().map(::JsonPrimitive)))) }
        }

    /**
     * The AI's jobs without those an edit ends (as the server does): an idea not sent yet is created with them, and its
     * jobs would otherwise still clean up what was corrected here. Null when nothing changes.
     */
    private fun assistAfter(current: IdeaEntity, contentChanged: Boolean, titleChanged: Boolean): JsonElement? {
        val jobs = (NotesJson.decodeFromString(JsonObject.serializer(), current.rawData)["assist"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.content } ?: return null
        val kept = jobs.filterNot { (contentChanged && (it == IdeaAssist.TIDY || it == IdeaAssist.CONTEXT)) || (titleChanged && it == "title") }
        return if (kept == jobs) null else if (kept.isEmpty()) JsonNull else JsonArray(kept.map(::JsonPrimitive))
    }

    /** The server's version of the idea, if everything changed here has reached it (else null: not synced yet). */
    suspend fun serverVersion(id: String): Long? =
        if (store.isPending(IDEA_TYPE, id)) null else dao.get(id)?.takeIf { it.deletedAt == null && it.version > 0 }?.version

    /**
     * The editor's save. The first time (nothing stored under [id] yet) it creates the idea there, the text as typed;
     * a fixed id keeps a save that was interrupted after writing from creating a second idea. Afterwards it writes only
     * fields that changed against [base], what the editor stored last (title trimmed, "" for none): a field changed
     * elsewhere in the meantime and not touched here is kept. False when there was nothing to create.
     */
    suspend fun edit(id: String, contextId: String, base: Pair<String, String>?, title: String, content: String, create: Boolean = true): Boolean {
        if (dao.get(id) != null) {
            save(id, title, content, base)
            return true
        }
        // An existing idea briefly missing (a full resync re-pulling): never write a stub over it.
        if (!create) return false
        if (title.isBlank() && content.isBlank()) return false
        val data = jsonOf(
            "contextId" to contextId,
            "title" to title.trim().takeIf { it.isNotEmpty() }?.take(MAX_TITLE),
            "content" to content.take(MAX_CONTENT),
            "state" to null,
            "icon" to null,
            "touchedAt" to SyncTime.now(clock),
        )
        store.batch { create(IDEA_TYPE, data, id) }
        return true
    }

    /**
     * Title and text as edited; only what changed is written (nothing when nothing did). With [base], a field equal to
     * it was not touched in the editor and stays as stored.
     */
    suspend fun save(id: String, title: String, content: String, base: Pair<String, String>? = null) {
        val current = dao.get(id) ?: return
        val newTitle = title.trim().takeIf { it.isNotEmpty() }?.take(MAX_TITLE)
        val titleEdited = base == null || title.trim() != base.first
        val contentEdited = base == null || content != base.second
        val newContent = content.take(MAX_CONTENT)
        val patch = buildMap<String, JsonElement> {
            if (titleEdited && newTitle != current.title) put("title", newTitle?.let(::JsonPrimitive) ?: JsonNull)
            if (contentEdited && newContent != current.content) put("content", JsonPrimitive(newContent))
            if (isNotEmpty()) put("touchedAt", JsonPrimitive(SyncTime.now(clock)))
            assistAfter(current, "content" in this, "title" in this)?.let { put("assist", it) }
        }
        // Saving an idea deleted elsewhere brings it back (an edit wins over a deletion).
        if (patch.isNotEmpty()) store.change(IDEA_TYPE, id, patch)
    }

    /** "Zur Idee …": a paragraph at the end. */
    suspend fun append(id: String, text: String) {
        val current = dao.get(id) ?: return
        val add = text.trim().takeIf { it.isNotEmpty() } ?: return
        val content = (if (current.content.isBlank()) add else current.content.trimEnd() + "\n\n" + add).take(MAX_CONTENT)
        store.change(IDEA_TYPE, id, buildMap {
            put("content", JsonPrimitive(content))
            put("touchedAt", JsonPrimitive(SyncTime.now(clock)))
            assistAfter(current, contentChanged = true, titleChanged = false)?.let { put("assist", it) }
        })
    }

    /** Archives ([IdeaStates]) or brings back (null). */
    suspend fun setState(id: String, state: String?) {
        val current = dao.get(id)?.takeIf { it.deletedAt == null } ?: return
        if (current.state != state) store.change(IDEA_TYPE, id, mapOf("state" to (state?.let(::JsonPrimitive) ?: JsonNull)))
    }

    /**
     * Hides the hint of [type] about [other] for good, and its mirror on the other idea (related, merge): the server
     * takes the dismissal (and nothing else of the list).
     */
    suspend fun dismiss(id: String, type: String, other: String) {
        dismissOne(id, type, other)
        if (IdeaHints.mirrored(type)) dismissOne(other, type, id)
    }

    private suspend fun dismissOne(id: String, type: String, other: String) {
        val current = dao.get(id)?.takeIf { it.deletedAt == null } ?: return
        val hints = NotesJson.decodeFromString(JsonObject.serializer(), current.rawData)["suggestions"] as? JsonArray ?: return
        val next = JsonArray(hints.map { h ->
            if (h is JsonObject && h.str("type") == type && h.str("ideaId") == other) JsonObject(h + ("dismissed" to JsonPrimitive(true))) else h
        })
        if (next != hints) store.change(IDEA_TYPE, id, mapOf("suggestions" to next))
    }

    /** "Idee von früher" of [contextId]: the living idea the server picked last (null: none yet). */
    suspend fun revisit(contextId: String): Pair<Idea, IdeaHint>? = dao.listLiving(contextId).asSequence()
        .map { it.toModel() }
        .mapNotNull { idea -> idea.hints.firstOrNull { it.type == IdeaHints.REVISIT }?.let { idea to it } }
        .maxByOrNull { it.second.day ?: "" }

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

        /** As on the server (`IdeaSyncHandler.MaxContentLength`): longer text would be rejected there for good. */
        const val MAX_CONTENT = 200_000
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
