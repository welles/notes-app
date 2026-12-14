package dev.welles.notes.feature.ideas.data

import dev.welles.notes.core.sync.ApiException
import dev.welles.notes.core.sync.ServerCalls
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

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
