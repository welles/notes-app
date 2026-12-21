package dev.welles.notes.feature.checklists

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.welles.notes.core.data.ContextHandler
import dev.welles.notes.core.data.LocalStore
import dev.welles.notes.core.data.RoomTransactionRunner
import dev.welles.notes.core.model.NotesJson
import dev.welles.notes.core.model.SyncEnvelope
import dev.welles.notes.feature.checklists.data.ChecklistText
import dev.welles.notes.feature.checklists.data.ChecklistsContextKind
import dev.welles.notes.feature.checklists.data.ChecklistsDatabase
import dev.welles.notes.feature.checklists.data.ICON_TYPE
import dev.welles.notes.feature.checklists.data.IconHandler
import dev.welles.notes.feature.checklists.data.ItemHandler
import dev.welles.notes.feature.checklists.data.RunHandler
import dev.welles.notes.feature.checklists.data.SectionHandler
import dev.welles.notes.feature.checklists.data.TemplateHandler
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

fun testChecklistsDatabase(): ChecklistsDatabase = Room.inMemoryDatabaseBuilder<ChecklistsDatabase>()
    .setDriver(BundledSQLiteDriver())
    .setQueryCoroutineContext(Dispatchers.IO)
    .build()

fun ChecklistsDatabase.store(clock: kotlin.time.Clock = kotlin.time.Clock.System) = LocalStore(
    listOf(
        ContextHandler(contextDao(), ChecklistsContextKind), TemplateHandler(templateDao()), RunHandler(runDao()),
        SectionHandler(sectionDao()), ItemHandler(itemDao()), IconHandler(iconDao()),
    ),
    outboxDao(), RoomTransactionRunner(this), clock,
)

/** The checklists contract fixtures (also future ones) and the shared icon id cases. */
class ChecklistsFixtureTest {
    private val repo = File(System.getProperty("notes.repoRoot") ?: "../..")
    private val root = File(repo, "api/fixtures")

    @Test
    fun icon_ids_match_the_shared_cases() {
        val doc = NotesJson.parseToJsonElement(File(repo, "api/checklist-icon-ids.json").readText()).jsonObject
        assertEquals(ChecklistText.iconNamespace.toString(), doc["namespace"]!!.jsonPrimitive.content)
        for (case in doc["cases"]!!.jsonArray) {
            val c = case.jsonObject
            val text = c["text"]!!.jsonPrimitive.content
            assertEquals(c["normalized"]!!.jsonPrimitive.content, ChecklistText.normalize(text), text)
            assertEquals(c["id"]!!.jsonPrimitive.content, ChecklistText.iconId(text), text)
        }
    }

    @Test
    fun checklists_fixtures_round_trip() = runTest {
        val files = root.walkTopDown().filter { it.isFile && it.extension == "json" }
            .map { it to NotesJson.parseToJsonElement(it.readText()).jsonObject }
            .filter { (_, doc) -> ((doc["envelope"] as? JsonObject)?.get("entityType") as? JsonPrimitive)?.content?.startsWith("checklists.") == true }
            .toList()
        assertTrue(files.size >= 10, "checklists fixtures found in $root")
        for ((file, doc) in files) {
            val db = testChecklistsDatabase()
            try {
                val store = db.store()
                val envelope = NotesJson.decodeFromJsonElement(SyncEnvelope.serializer(), doc["envelope"]!!)
                assertTrue(store.applyRemote(envelope), file.name)
                assertEquals(envelope.deleted, store.handler(envelope.entityType).get(envelope.id)!!.deleted, file.name)
                if ((doc["expect"] as? JsonPrimitive)?.content != "roundtrip" || envelope.deleted) continue

                val field = when (envelope.entityType) {
                    ICON_TYPE -> "icon"
                    ChecklistsContextKind.type -> "name"
                    else -> "title"
                }
                store.change(envelope.entityType, envelope.id, mapOf(field to JsonPrimitive("geändert")))
                val pushed = NotesJson.decodeFromString(JsonObject.serializer(), db.outboxDao().all().single().payload)
                for ((key, value) in envelope.data) {
                    if (key in setOf(field, "modifiedAt", "deletedAt", "version")) continue
                    assertEquals(value, pushed[key], "${file.name}: field '$key' must survive")
                }
            } finally {
                db.close()
            }
        }
    }
}
