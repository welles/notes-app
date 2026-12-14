package dev.welles.notes.feature.ideas

import dev.welles.notes.core.data.ContextHandler
import dev.welles.notes.core.data.LocalStore
import dev.welles.notes.core.data.RoomTransactionRunner
import dev.welles.notes.core.model.NotesJson
import dev.welles.notes.core.model.SyncEnvelope
import dev.welles.notes.feature.ideas.data.IDEA_TYPE
import dev.welles.notes.feature.ideas.data.IdeaHandler
import dev.welles.notes.feature.ideas.data.IdeasContextKind
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * The ideas contract fixtures (also future ones): applied, a local edit keeps every other field, unknown ones included;
 * a tombstone arrives deleted. Skips while the fixtures are not in the repository yet.
 */
class IdeasFixtureTest {
    private val root = File(System.getProperty("notes.repoRoot") ?: "../..", "api/fixtures")

    private fun fixtures(): List<Pair<File, JsonObject>> = root.walkTopDown().filter { it.isFile && it.extension == "json" }
        .map { it to NotesJson.parseToJsonElement(it.readText()).jsonObject }
        .filter { (_, doc) ->
            val type = ((doc["envelope"] as? JsonObject)?.get("entityType") as? JsonPrimitive)?.content
            type?.startsWith("ideas.") == true
        }
        .toList()

    @Test
    fun ideas_fixtures_round_trip() = runTest {
        if (!File(root, "ideas.idea").isDirectory) {
            println("IdeasFixtureTest: no api/fixtures/ideas.idea yet, skipped")
            return@runTest
        }
        val files = fixtures()
        assertTrue(files.size >= 3, "ideas fixtures found in $root")
        for ((file, doc) in files) {
            val db = testIdeasDatabase()
            try {
                val store = LocalStore(listOf(ContextHandler(db.contextDao(), IdeasContextKind), IdeaHandler(db.ideaDao())), db.outboxDao(), RoomTransactionRunner(db))
                val envelope = NotesJson.decodeFromJsonElement(SyncEnvelope.serializer(), doc["envelope"]!!)
                assertTrue(store.applyRemote(envelope), file.name)
                val handler = store.handler(envelope.entityType)
                assertEquals(envelope.deleted, handler.get(envelope.id)!!.deleted, file.name)
                if ((doc["expect"] as? JsonPrimitive)?.content != "roundtrip" || envelope.deleted) continue

                val field = if (envelope.entityType == IDEA_TYPE) "content" else "name"
                store.change(envelope.entityType, envelope.id, mapOf(field to JsonPrimitive("geändert")))

                val pushed = NotesJson.decodeFromString(JsonObject.serializer(), db.outboxDao().all().single().payload)
                for ((key, value) in envelope.data) {
                    if (key in setOf(field, "modifiedAt", "deletedAt", "version")) continue
                    assertEquals(value, pushed[key], "${file.name}: field '$key' must survive")
                }
                assertEquals(JsonPrimitive("geändert"), pushed[field], file.name)
            } finally {
                db.close()
            }
        }
    }
}
