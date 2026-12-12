package dev.welles.notes.feature.tasks

import dev.welles.notes.core.data.ContextHandler
import dev.welles.notes.core.data.LocalStore
import dev.welles.notes.core.data.RoomTransactionRunner
import dev.welles.notes.core.model.NotesJson
import dev.welles.notes.core.model.SyncEnvelope
import dev.welles.notes.feature.tasks.data.TASK_TYPE
import dev.welles.notes.feature.tasks.data.TaskHandler
import dev.welles.notes.feature.tasks.data.TasksContextKind
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * The tasks contract fixtures (also future ones): applied, a local edit keeps every other field, unknown ones included;
 * a tombstone arrives deleted. Skips while the fixtures are not in the repository yet.
 */
class TasksFixtureTest {
    private val root = File(System.getProperty("notes.repoRoot") ?: "../..", "api/fixtures")

    private fun fixtures(): List<Pair<File, JsonObject>> = root.walkTopDown().filter { it.isFile && it.extension == "json" }
        .map { it to NotesJson.parseToJsonElement(it.readText()).jsonObject }
        .filter { (_, doc) ->
            val type = ((doc["envelope"] as? JsonObject)?.get("entityType") as? JsonPrimitive)?.content
            type?.startsWith("tasks.") == true
        }
        .toList()

    @Test
    fun tasks_fixtures_round_trip() = runTest {
        if (!File(root, "tasks.task").isDirectory) {
            println("TasksFixtureTest: no api/fixtures/tasks.task yet, skipped")
            return@runTest
        }
        val files = fixtures()
        assertTrue(files.size >= 3, "tasks fixtures found in $root")
        for ((file, doc) in files) {
            val db = testTasksDatabase()
            try {
                val store = LocalStore(listOf(ContextHandler(db.contextDao(), TasksContextKind), TaskHandler(db.taskDao())), db.outboxDao(), RoomTransactionRunner(db))
                val envelope = NotesJson.decodeFromJsonElement(SyncEnvelope.serializer(), doc["envelope"]!!)
                // tasks.place comes to the apps with reminders (docs/task-reminders.md, step 3).
                if (store.handlerOrNull(envelope.entityType) == null) continue
                assertTrue(store.applyRemote(envelope), file.name)
                val handler = store.handler(envelope.entityType)
                assertEquals(envelope.deleted, handler.get(envelope.id)!!.deleted, file.name)
                if ((doc["expect"] as? JsonPrimitive)?.content != "roundtrip" || envelope.deleted) continue

                val field = if (envelope.entityType == TASK_TYPE) "title" else "name"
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
