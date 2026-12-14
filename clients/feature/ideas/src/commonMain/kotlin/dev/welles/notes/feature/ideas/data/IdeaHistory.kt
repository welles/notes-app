package dev.welles.notes.feature.ideas.data

import dev.welles.notes.core.data.bool
import dev.welles.notes.core.data.str
import dev.welles.notes.core.sync.ServerCalls
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** One version of an idea, as the server keeps it. [lost]: a change that lost a conflict (never the idea's text). */
data class IdeaRevision(
    val id: String,
    val seq: Int,
    val createdAt: String,
    val updatedAt: String,
    val author: String,
    val lost: Boolean,
    val title: String?,
    val content: String,
) {
    val authorLabel: String get() = when (author) {
        "claude" -> "Claude"
        "web" -> "Web"
        else -> "App"
    }
}

/** The history of an idea: on the server only, so read online ([ServerCalls]). */
class IdeaHistory(private val calls: ServerCalls) {
    /** Newest first; null when the server does not know the idea (not synced yet). */
    suspend fun revisions(ideaId: String): List<IdeaRevision>? =
        (calls.getJson("/api/ideas/$ideaId/revisions") as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(::revision) }

    /** Brings back [revision] as a new version; it arrives with the next sync. False when gone. */
    suspend fun restore(ideaId: String, revision: String): Boolean = calls.post("/api/ideas/$ideaId/revisions/$revision/restore")

    companion object {
        fun revision(o: JsonObject): IdeaRevision? = IdeaRevision(
            id = o.str("id") ?: return null,
            seq = (o["seq"] as? JsonPrimitive)?.intOrNull ?: 0,
            createdAt = o.str("createdAt") ?: "",
            updatedAt = o.str("updatedAt") ?: "",
            author = o.str("author") ?: "app",
            lost = o.bool("lost"),
            title = o.str("title"),
            content = o.str("content") ?: "",
        )

        /** The newest version stored before [index] (a lost change compares to what it lost against). */
        fun before(revisions: List<IdeaRevision>, index: Int): IdeaRevision? = revisions.drop(index + 1).firstOrNull { !it.lost }

        /** The idea's current text: the newest version that is not a lost change. */
        fun current(revisions: List<IdeaRevision>): IdeaRevision? = revisions.firstOrNull { !it.lost }
    }
}
