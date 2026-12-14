package dev.welles.notes.feature.ideas.data

import dev.welles.notes.core.sync.ApiException
import dev.welles.notes.core.sync.ServerCalls
import dev.welles.notes.core.model.NotesJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** One message of a conversation with Claude (kept only while it is shown). */
data class ChatMessage(val fromUser: Boolean, val text: String)

/** How Claude's answer in a conversation ended (the first five as the server says). */
enum class ChatEnd(val message: String?) {
    Done(null),
    Cut("Antwort abgebrochen"),
    Refused("Darauf antwortet Claude nicht"),
    Failed("Keine Antwort · bitte nochmal"),
    Unavailable("Claude ist gerade nicht erreichbar"),
    Unsuitable("Zu lang für ein Gespräch"),
    Gone("Diese Idee gibt es nicht mehr"),
    NoAccess("Zugangsdaten prüfen"),
    Offline("Nur online"),
    NotSynced("Noch nicht synchronisiert"),
    ;

    companion object {
        /** The ends the server names. */
        val fromServer = listOf(Done, Cut, Refused, Failed, Unavailable)
    }
}

/** What arrives while Claude answers. */
sealed interface ChatEvent {
    data class Text(val delta: String) : ChatEvent
    data class Searching(val query: String?) : ChatEvent
    data class Source(val url: String, val title: String) : ChatEvent
    data class End(val reason: ChatEnd) : ChatEvent
}

/** How Claude's work on an idea went; [message] for anything but [Done]. */
enum class WriteOutcome(val message: String) {
    Done(""),
    Changed("Woanders geändert · bitte nochmal"),
    NotSynced("Noch nicht synchronisiert"),
    Unsuitable("Zu lang für Claude"),
    Unavailable("Claude ist gerade nicht erreichbar"),
    Failed("Claude hat nichts Brauchbares geliefert"),
    Offline("Nur online"),
    /** The server took longer than the connection waits: Claude's version still comes with the sync. */
    Pending("Claude arbeitet noch · kommt mit dem Sync"),
    NoAccess("Zugangsdaten prüfen"),
    NotCreated("Nicht angelegt"),
    /** No answer in time: the task may have been made, it then comes with the sync. */
    Unsure("Keine Antwort · erst nach dem nächsten Sync nochmal versuchen"),
    Gone("Diese Idee gibt es nicht mehr"),
    NotLinked("Nicht verknüpft"),
}

/**
 * Claude works on an idea on the server (online only): orders it, asks questions about it, writes the answers in. The
 * result arrives with the sync. Each call names the server's version of the idea, so Claude works on what is shown.
 */
class IdeaWriting(private val calls: ServerCalls) {
    suspend fun arrange(id: String, version: Long): WriteOutcome =
        call { calls.postJson("/api/ideas/$id/arrange", versionOf(version), LONG) }.first

    suspend fun questions(id: String, version: Long): Pair<WriteOutcome, List<String>> {
        val (outcome, answer) = call { calls.postJson("/api/ideas/$id/questions", versionOf(version), SHORT) }
        val questions = ((answer as? JsonObject)?.get("questions") as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { q -> q.isNotEmpty() } }.orEmpty()
        return when {
            // Questions write nothing: none will come with the sync.
            outcome == WriteOutcome.Pending -> WriteOutcome.Unavailable to emptyList()
            outcome != WriteOutcome.Done -> outcome to emptyList()
            questions.isEmpty() -> WriteOutcome.Failed to emptyList()
            else -> outcome to questions
        }
    }

    /**
     * "Daraus Aufgabe machen" (not Claude's work, but on the server too): a task named [title] in the default context of
     * tasks, linking to the idea; the idea's line linking to the task arrives with the sync.
     */
    suspend fun makeTask(id: String, title: String): WriteOutcome {
        val outcome = call { calls.postJson("/api/ideas/$id/task", buildJsonObject { put("title", title.trim()) }, SHORT) }.first
        return when (outcome) {
            WriteOutcome.Done, WriteOutcome.Offline, WriteOutcome.NoAccess, WriteOutcome.Gone -> outcome
            WriteOutcome.Pending -> WriteOutcome.Unsure
            else -> WriteOutcome.NotCreated
        }
    }

    /**
     * Claude's answer in a conversation about the idea (online, nothing is written): [messages] alternate, first and last
     * by the person. Always ends with [ChatEvent.End], also when the server cannot be reached.
     */
    fun chat(id: String, messages: List<ChatMessage>): Flow<ChatEvent> = flow {
        var ended = false
        // Stops at end: the connection may take a while to close after it (engines notice the server's close late).
        calls.postEvents("/api/ideas/$id/chat", buildJsonObject { put("messages", messagesOf(messages)) }).transformWhile { (name, data) ->
            emit(name to data)
            name != "end"
        }.collect { (name, data) ->
            val json = runCatching { NotesJson.parseToJsonElement(data) as? JsonObject }.getOrNull() ?: JsonObject(emptyMap())
            fun field(key: String) = (json[key] as? JsonPrimitive)?.contentOrNull
            when (name) {
                "text" -> field("text")?.let { emit(ChatEvent.Text(it)) }
                "search" -> emit(ChatEvent.Searching(field("query")))
                "source" -> {
                    val url = field("url")
                    if (url != null && (url.startsWith("https://") || url.startsWith("http://"))) emit(ChatEvent.Source(url, field("title")?.ifBlank { null } ?: url))
                }
                "end" -> {
                    ended = true
                    emit(ChatEvent.End(ChatEnd.fromServer.firstOrNull { it.name.equals(field("reason"), ignoreCase = true) } ?: ChatEnd.Failed))
                }
            }
        }
        if (!ended) emit(ChatEvent.End(ChatEnd.Cut)) // the connection ended without saying how
    }.catch { e ->
        emit(ChatEvent.End(when (e) {
            is ApiException.Http -> when (e.status) {
                404 -> ChatEnd.Gone
                422 -> ChatEnd.Unsuitable
                503 -> ChatEnd.Unavailable
                else -> ChatEnd.Failed
            }
            is ApiException.Unauthorized -> ChatEnd.NoAccess
            is ApiException.Network -> if (e.timedOut) ChatEnd.Failed else ChatEnd.Offline
            else -> ChatEnd.Offline
        }))
    }

    /** "Ins Dokument übernehmen": Claude writes what came out of the conversation into the idea at [version]. */
    suspend fun adopt(id: String, version: Long, messages: List<ChatMessage>): WriteOutcome {
        val body = buildJsonObject {
            put("version", version)
            put("messages", messagesOf(messages))
        }
        return call { calls.postJson("/api/ideas/$id/chat/adopt", body, LONG) }.first
    }

    /** "Verknüpfen": each of the two ideas gets a line linking to the other (on the server; it arrives with the sync). */
    suspend fun link(id: String, other: String): WriteOutcome =
        when (val outcome = call { calls.postJson("/api/ideas/$id/link", buildJsonObject { put("ideaId", other) }) }.first) {
            WriteOutcome.Done, WriteOutcome.Offline, WriteOutcome.NoAccess -> outcome
            WriteOutcome.Pending -> WriteOutcome.Unsure
            else -> WriteOutcome.NotLinked // gone meanwhile, or a line would not fit
        }

    /**
     * "Ausblenden": the hint, and its mirror on the other idea, for good. On the server and not as an edit here: a hint
     * is no edit, an edit made before elsewhere must still win (the app would send the whole idea, newly timed).
     */
    suspend fun dismiss(id: String, type: String, other: String): WriteOutcome {
        val body = buildJsonObject {
            put("type", type)
            put("ideaId", other)
        }
        return when (val outcome = call { calls.postJson("/api/ideas/$id/dismiss", body) }.first) {
            WriteOutcome.Done, WriteOutcome.Offline, WriteOutcome.NoAccess, WriteOutcome.Gone -> outcome
            else -> WriteOutcome.Unsure
        }
    }

    /** "Zusammenführen": Claude writes [other] into the idea at [version]; the other is let go. */
    suspend fun merge(id: String, version: Long, other: String): WriteOutcome {
        val body = buildJsonObject {
            put("ideaId", other)
            put("version", version)
        }
        return call { calls.postJson("/api/ideas/$id/merge", body, LONG) }.first
    }

    private fun messagesOf(messages: List<ChatMessage>) = buildJsonArray {
        messages.forEach { add(buildJsonObject { put("role", if (it.fromUser) "user" else "assistant"); put("text", it.text) }) }
    }

    /** [answers]: question to answer; empty answers are left out. */
    suspend fun answer(id: String, version: Long, answers: List<Pair<String, String>>): WriteOutcome {
        val body = buildJsonObject {
            put("version", version)
            put("answers", buildJsonArray {
                answers.filter { it.second.isNotBlank() }.forEach { (q, a) -> add(buildJsonObject { put("question", q); put("answer", a.trim()) }) }
            })
        }
        return call { calls.postJson("/api/ideas/$id/answers", body, LONG) }.first
    }

    private fun versionOf(version: Long) = buildJsonObject { put("version", version) }

    private suspend fun call(request: suspend () -> kotlinx.serialization.json.JsonElement?): Pair<WriteOutcome, kotlinx.serialization.json.JsonElement?> = try {
        val answer = request()
        (if (answer == null) WriteOutcome.Gone else WriteOutcome.Done) to answer
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException.Http) {
        when (e.status) {
            409 -> WriteOutcome.Changed
            422 -> WriteOutcome.Unsuitable
            503 -> WriteOutcome.Unavailable
            504, 524 -> WriteOutcome.Pending // a proxy gave up waiting, the server goes on
            else -> WriteOutcome.Failed
        } to null
    } catch (e: ApiException.Unauthorized) {
        WriteOutcome.NoAccess to null
    } catch (e: ApiException.Network) {
        (if (e.timedOut) WriteOutcome.Pending else WriteOutcome.Offline) to null
    } catch (e: Exception) {
        WriteOutcome.Offline to null
    }

    companion object {
        /** Writing out a long text takes Claude a few minutes. */
        const val LONG = 6 * 60_000L
        const val SHORT = 3 * 60_000L
    }
}
