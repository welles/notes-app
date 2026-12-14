package dev.welles.notes.feature.ideas

import dev.welles.notes.core.model.MetaResponse
import dev.welles.notes.core.model.PullResponse
import dev.welles.notes.core.model.PushEnvelope
import dev.welles.notes.core.model.PushResponse
import dev.welles.notes.core.sync.ApiException
import dev.welles.notes.core.sync.CredentialStore
import dev.welles.notes.core.sync.NotesApi
import dev.welles.notes.core.sync.ServerCalls
import dev.welles.notes.core.sync.ServerConfig
import dev.welles.notes.feature.ideas.data.IdeaWriting
import dev.welles.notes.feature.ideas.data.WriteOutcome
import dev.welles.notes.feature.ideas.data.ChatEnd
import dev.welles.notes.feature.ideas.data.ChatEvent
import kotlinx.coroutines.flow.toList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.add

/** Claude's work on an idea as the app asks for it: the version sent, the answers, and what each server answer means. */
class IdeaWritingTest {
    private class FakeApi(var reply: (String, JsonElement) -> JsonElement?) : NotesApi {
        val sent = mutableListOf<Pair<String, JsonElement>>()
        val timeouts = mutableListOf<Long>()
        override suspend fun meta(): MetaResponse = error("not used")
        override suspend fun pull(since: Long, limit: Int, types: Set<String>?): PullResponse = error("not used")
        override suspend fun push(changes: List<PushEnvelope>): PushResponse = error("not used")
        var events: (String, JsonElement) -> kotlinx.coroutines.flow.Flow<Pair<String, String>> = { _, _ -> kotlinx.coroutines.flow.emptyFlow() }
        override fun postEvents(path: String, body: JsonElement, timeoutMillis: Long) = events(path, body)

        override suspend fun postJson(path: String, body: JsonElement, timeoutMillis: Long): JsonElement? {
            sent += path to body
            timeouts += timeoutMillis
            return reply(path, body)
        }
    }

    private class Connected(private val config: ServerConfig?) : CredentialStore {
        override suspend fun load() = config
        override suspend fun save(config: ServerConfig) = Unit
        override suspend fun clear() = Unit
    }

    private val api = FakeApi { _, _ -> JsonNull }
    private val writing = IdeaWriting(ServerCalls(Connected(ServerConfig("https://notes.example"))) { api })

    @Test
    fun claude_works_on_the_version_shown_and_takes_its_time() = runTest {
        assertEquals(WriteOutcome.Done, writing.arrange("i1", 42))
        val (path, body) = api.sent.single()
        assertEquals("/api/ideas/i1/arrange", path)
        assertEquals(42, body.jsonObject["version"]!!.jsonPrimitive.long)
        assertEquals(IdeaWriting.LONG, api.timeouts.single())
    }

    @Test
    fun questions_come_back_and_only_given_answers_are_sent() = runTest {
        api.reply = { path, _ ->
            if (path.endsWith("/questions")) buildJsonObject { putJsonArray("questions") { add("Wie viel Sonne?"); add(" "); add("Welche Kräuter?") } } else JsonNull
        }
        assertEquals(WriteOutcome.Done to listOf("Wie viel Sonne?", "Welche Kräuter?"), writing.questions("i1", 7))
        assertEquals(WriteOutcome.Done, writing.answer("i1", 7, listOf("Wie viel Sonne?" to " Südseite ", "Welche Kräuter?" to "  ")))
        val answers = api.sent.last().second.jsonObject["answers"]!!.jsonArray
        assertEquals(1, answers.size)
        assertEquals("Südseite", answers[0].jsonObject["answer"]!!.jsonPrimitive.content)
        api.reply = { _, _ -> buildJsonObject { putJsonArray("questions") {} } }
        assertEquals(WriteOutcome.Failed to emptyList<String>(), writing.questions("i1", 7))
    }

    @Test
    fun what_each_answer_of_the_server_means() = runTest {
        for ((status, outcome) in listOf(409 to WriteOutcome.Changed, 422 to WriteOutcome.Unsuitable, 503 to WriteOutcome.Unavailable, 502 to WriteOutcome.Failed, 500 to WriteOutcome.Failed)) {
            api.reply = { _, _ -> throw ApiException.Http(status, "") }
            assertEquals(outcome, writing.arrange("i1", 1), "HTTP $status")
        }
        api.reply = { _, _ -> throw ApiException.Http(524, "") }
        assertEquals(WriteOutcome.Pending, writing.arrange("i1", 1))
        api.reply = { _, _ -> throw ApiException.Network(RuntimeException("timeout"), timedOut = true) }
        assertEquals(WriteOutcome.Pending, writing.arrange("i1", 1))
        api.reply = { _, _ -> throw ApiException.Unauthorized("HTTP 401") }
        assertEquals(WriteOutcome.NoAccess, writing.arrange("i1", 1))
        api.reply = { _, _ -> null }
        assertEquals(WriteOutcome.Gone, writing.arrange("i1", 1))
        api.reply = { _, _ -> throw ApiException.Network(RuntimeException("offline")) }
        assertEquals(WriteOutcome.Offline, writing.arrange("i1", 1))
        val unconnected = IdeaWriting(ServerCalls(Connected(null)) { api })
        assertEquals(WriteOutcome.Offline, unconnected.arrange("i1", 1))
    }

    @Test
    fun a_task_is_made_with_its_title() = runTest {
        var sent: Pair<String, String>? = null
        api.reply = { path, body -> sent = path to body.toString(); kotlinx.serialization.json.buildJsonObject { put("taskId", kotlinx.serialization.json.JsonPrimitive("t1")) } }
        assertEquals(WriteOutcome.Done, writing.makeTask("i1", " Holz bestellen "))
        assertEquals("/api/ideas/i1/task" to "{\"title\":\"Holz bestellen\"}", sent)
        api.reply = { _, _ -> throw ApiException.Http(503, "") }
        assertEquals(WriteOutcome.NotCreated, writing.makeTask("i1", "x"))
        api.reply = { _, _ -> null }
        assertEquals(WriteOutcome.Gone, writing.makeTask("i1", "x"))
    }

    @Test
    fun a_conversation_streams_and_always_ends() = runTest {
        var sent: Pair<String, String>? = null
        api.events = { path, body ->
            sent = path to body.toString()
            kotlinx.coroutines.flow.flowOf(
                "search" to "{\"query\":null}",
                "text" to "{\"text\":\"Gibt \\u0022es\\u0022\"}",
                "source" to "{\"url\":\"javascript:alert(1)\",\"title\":\"böse\"}",
                "source" to "{\"url\":\"https://example.com\",\"title\":\"\"}",
                "end" to "{\"reason\":\"done\"}",
                "text" to "{\"text\":\"danach\"}",
            )
        }
        val events = writing.chat("i1", listOf(dev.welles.notes.feature.ideas.data.ChatMessage(true, "Gibt es das?"))).toList()
        assertEquals(
            listOf(ChatEvent.Searching(null), ChatEvent.Text("Gibt \"es\""), ChatEvent.Source("https://example.com", "https://example.com"), ChatEvent.End(ChatEnd.Done)),
            events,
        )
        assertEquals("/api/ideas/i1/chat" to "{\"messages\":[{\"role\":\"user\",\"text\":\"Gibt es das?\"}]}", sent)

        api.events = { _, _ -> kotlinx.coroutines.flow.flow { throw ApiException.Http(503, "") } }
        assertEquals(listOf<ChatEvent>(ChatEvent.End(ChatEnd.Unavailable)), writing.chat("i1", emptyList()).toList())
        api.events = { _, _ -> kotlinx.coroutines.flow.flow { emit("text" to "{\"text\":\"Halb\"}"); throw ApiException.Network(RuntimeException("weg")) } }
        assertEquals(listOf(ChatEvent.Text("Halb"), ChatEvent.End(ChatEnd.Offline)), writing.chat("i1", emptyList()).toList())
        api.events = { _, _ -> kotlinx.coroutines.flow.flowOf("text" to "{\"text\":\"Ohne Ende\"}") }
        assertEquals(listOf(ChatEvent.Text("Ohne Ende"), ChatEvent.End(ChatEnd.Cut)), writing.chat("i1", emptyList()).toList())
    }
}
