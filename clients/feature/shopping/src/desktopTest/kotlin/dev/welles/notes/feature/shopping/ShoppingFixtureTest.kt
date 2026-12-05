package dev.welles.notes.feature.shopping

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.welles.notes.core.data.LocalStore
import dev.welles.notes.core.data.RoomTransactionRunner
import dev.welles.notes.core.model.NotesJson
import dev.welles.notes.core.model.SyncEnvelope
import dev.welles.notes.feature.shopping.data.ShoppingItemHandler
import dev.welles.notes.feature.shopping.data.ShoppingProductHandler
import dev.welles.notes.feature.shopping.data.ShoppingStoreHandler
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** The shopping contract fixtures (also the future ones): a local edit keeps every other field, unknown ones included. */
class ShoppingFixtureTest {
    private val root = File(System.getProperty("notes.repoRoot") ?: "../..", "api/fixtures")

    @Test
    fun shopping_fixtures_round_trip() = runTest {
        val files = root.walkTopDown().filter { it.isFile && it.extension == "json" }
            .map { it to NotesJson.parseToJsonElement(it.readText()).jsonObject }
            // Only the round-trip cases of the shopping types; other fixtures may look different.
            .filter { (_, doc) ->
                val type = ((doc["envelope"] as? JsonObject)?.get("entityType") as? JsonPrimitive)?.content
                type?.startsWith("shopping.") == true && (doc["expect"] as? JsonPrimitive)?.content == "roundtrip"
            }
            .toList()
        assertTrue(files.size >= 8, "shopping fixtures found in $root")
        for ((file, doc) in files) {
            val db = Room.inMemoryDatabaseBuilder<TestShoppingDatabase>().setDriver(BundledSQLiteDriver()).setQueryCoroutineContext(Dispatchers.IO).build()
            try {
                val store = LocalStore(
                    listOf(ShoppingItemHandler(db.itemDao()), ShoppingProductHandler(db.productDao()), ShoppingStoreHandler(db.storeDao())),
                    db.outboxDao(), RoomTransactionRunner(db),
                )
                val envelope = NotesJson.decodeFromJsonElement(SyncEnvelope.serializer(), doc["envelope"]!!)
                assertTrue(store.applyRemote(envelope), file.name)

                store.change(envelope.entityType, envelope.id, mapOf("name" to JsonPrimitive("geändert")))

                val pushed = NotesJson.decodeFromString(JsonObject.serializer(), db.outboxDao().all().single().payload)
                for ((key, value) in envelope.data) {
                    if (key in setOf("name", "modifiedAt", "deletedAt", "version")) continue
                    assertEquals(value, pushed[key], "${file.name}: field '$key' must survive")
                }
                assertEquals(JsonPrimitive("geändert"), pushed["name"], file.name)
            } finally {
                db.close()
            }
        }
    }
}
