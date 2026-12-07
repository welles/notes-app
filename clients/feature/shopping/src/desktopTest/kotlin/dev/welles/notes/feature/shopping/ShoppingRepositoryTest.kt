package dev.welles.notes.feature.shopping

import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.welles.notes.core.data.LocalEntityHandler
import dev.welles.notes.core.data.LocalRecord
import dev.welles.notes.core.data.LocalStore
import dev.welles.notes.core.data.OutboxDao
import dev.welles.notes.core.data.OutboxEntry
import dev.welles.notes.core.data.RoomTransactionRunner
import dev.welles.notes.core.data.jsonOf
import dev.welles.notes.core.data.long
import dev.welles.notes.core.data.str
import dev.welles.notes.feature.shopping.data.ITEM_TYPE
import dev.welles.notes.feature.shopping.data.ItemEdit
import dev.welles.notes.feature.shopping.data.PRODUCT_TYPE
import dev.welles.notes.feature.shopping.data.ShoppingItemDao
import dev.welles.notes.feature.shopping.data.ShoppingItemEntity
import dev.welles.notes.feature.shopping.data.ShoppingItemHandler
import dev.welles.notes.feature.shopping.data.ShoppingProduct
import dev.welles.notes.feature.shopping.data.ShoppingProductDao
import dev.welles.notes.feature.shopping.data.ShoppingProductEntity
import dev.welles.notes.feature.shopping.data.ShoppingProductHandler
import dev.welles.notes.feature.shopping.data.ShoppingRepository
import dev.welles.notes.feature.shopping.data.ShoppingStoreDao
import dev.welles.notes.feature.shopping.data.ShoppingStoreEntity
import dev.welles.notes.feature.shopping.data.ShoppingStoreHandler
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

@Database(entities = [OutboxEntry::class, dev.welles.notes.core.data.SyncStateEntry::class, dev.welles.notes.core.data.LocalSetting::class, ShoppingItemEntity::class, ShoppingProductEntity::class, ShoppingStoreEntity::class], version = 3, exportSchema = false)
abstract class TestShoppingDatabase : RoomDatabase() {
    abstract fun outboxDao(): OutboxDao
    abstract fun syncStateDao(): dev.welles.notes.core.data.SyncStateDao
    abstract fun localSettingsDao(): dev.welles.notes.core.data.LocalSettingsDao
    abstract fun itemDao(): ShoppingItemDao
    abstract fun productDao(): ShoppingProductDao
    abstract fun storeDao(): ShoppingStoreDao
}

private class TestClock(var now: Instant = Instant.parse("2026-12-05T10:00:00Z")) : Clock {
    override fun now() = now
}

class ShoppingRepositoryTest {
    private val clock = TestClock()
    private val db = Room.inMemoryDatabaseBuilder<TestShoppingDatabase>()
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.IO)
        .build()
    private val items = ShoppingItemHandler(db.itemDao())
    private val products = ShoppingProductHandler(db.productDao())
    private val store = LocalStore(listOf(items, products, ShoppingStoreHandler(db.storeDao())), db.outboxDao(), RoomTransactionRunner(db), clock)
    private val repo = ShoppingRepository(db.itemDao(), db.productDao(), db.storeDao(), store, clock)

    private fun parsed(payload: String) = dev.welles.notes.core.model.NotesJson.decodeFromString(JsonObject.serializer(), payload)

    @AfterTest
    fun close() = db.close()

    /** A product as the server knows it (bought before, category filled in). */
    private suspend fun known(
        name: String, category: String? = "dairy", bought: Long = 3, lastBought: String? = "2026-12-01T10:00:00.000Z",
        icon: String? = null, lastStore: String? = null,
    ) {
        val id = ShoppingText.productId(name)
        products.put(
            LocalRecord(
                id, 5, false,
                jsonOf(
                    "id" to id, "createdAt" to "2026-11-01T10:00:00.000Z", "modifiedAt" to "2026-12-01T10:00:00.000Z", "deletedAt" to null,
                    "version" to 5, "name" to name, "category" to category,
                    "purchaseCount" to bought, "lastPurchasedAt" to lastBought, "lastStoreId" to lastStore,
                ).let { if (icon == null) it else JsonObject(it + ("icon" to JsonPrimitive(icon))) },
            ),
        )
    }

    @Test
    fun adding_creates_the_entry_and_the_product_once() = runTest {
        val first = assertNotNull(repo.add("2 Hafer Milch"))
        val item = assertNotNull(items.get(first.id)).data
        assertEquals("Hafer Milch", item.str("name"))
        assertEquals("2", item.str("quantity"))
        assertNull(item.str("category"))

        val product = assertNotNull(products.get(ShoppingText.productId("hafer  milch"))).data
        assertEquals("Hafer Milch", product.str("name"))
        assertEquals(0, product.long("purchaseCount"))
        // Entry and product travel in the same push.
        assertEquals(1, db.outboxDao().all().map { it.batchId }.distinct().size)

        val again = assertNotNull(repo.add("3 hafer milch"))
        assertTrue(again.existed)
        assertEquals(first.id, again.id)
        assertEquals("3", items.get(first.id)!!.data.str("quantity"))
        assertEquals(1, repo.items.first().size)
    }

    @Test
    fun the_icon_is_kept_on_every_product_write_and_cleared_only_on_request() = runTest {
        val svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 64 64\"><circle cx=\"32\" cy=\"32\" r=\"20\" /></svg>"
        known("Milch", icon = svg)
        assertEquals(svg, repo.products.first().single().icon)

        val id = repo.add("Milch")!!.id
        repo.setChecked(id, true)
        repo.complete(listOf(id))
        // The app pushes the whole product: the icon goes along unchanged.
        val pushed = parsed(db.outboxDao().all().single { it.entityType == PRODUCT_TYPE }.payload)
        assertEquals(JsonPrimitive(svg), pushed["icon"])
        db.outboxDao().all().forEach { db.outboxDao().delete(it.entityType, it.entityId) }

        repo.clearIcon("milch")
        assertNull(products.get(ShoppingText.productId("Milch"))!!.data.str("icon"))
        assertEquals(JsonNull, parsed(db.outboxDao().all().single().payload)["icon"])
        assertNull(repo.products.first().single().icon)

        repo.clearIcon("Milch") // nothing left to clear
        assertEquals(1, db.outboxDao().all().size)
    }

    @Test
    fun a_known_product_brings_its_name_and_category() = runTest {
        known("Milch")
        val id = assertNotNull(repo.add("milch")).id
        val item = repo.item(id)!!
        assertEquals("Milch", item.name)
        assertEquals("dairy", item.category)
        assertEquals(listOf(ITEM_TYPE), db.outboxDao().all().map { it.entityType })
    }

    @Test
    fun completing_puts_the_given_checked_items_away_and_counts_them_as_bought() = runTest {
        known("Milch")
        val milk = repo.add("Milch")!!.id
        val bread = repo.add("Brot")!!.id
        val butter = repo.add("Butter")!!.id
        val eggs = repo.add("Eier")!!.id
        clock.now += 1.minutes
        repo.setChecked(milk, true)
        repo.setChecked(bread, true)
        repo.setChecked(eggs, true)

        // Butter is not checked, the eggs are not asked for.
        assertEquals(2, repo.complete(listOf(milk, bread, butter)))

        assertTrue(items.get(milk)!!.deleted)
        assertTrue(items.get(bread)!!.deleted)
        assertEquals(listOf("Butter"), repo.openItems().map { it.name })
        assertEquals(false, items.get(eggs)!!.deleted)
        val milkProduct = products.get(ShoppingText.productId("Milch"))!!.data
        assertEquals(4, milkProduct.long("purchaseCount"))
        assertEquals("2026-12-05T10:01:00.000Z", milkProduct.str("lastPurchasedAt"))
        assertEquals(1, products.get(ShoppingText.productId("Brot"))!!.data.long("purchaseCount"))
        assertEquals(0, repo.complete(listOf(milk)))
    }

    @Test
    fun editing_teaches_the_product_its_category() = runTest {
        val id = repo.add("Hack")!!.id
        repo.update(repo.item(id)!!, ItemEdit("Hack", "500 g", "meat", null))

        val item = repo.item(id)!!
        assertEquals("500 g", item.quantity)
        assertEquals("meat", item.category)
        val product = products.get(ShoppingText.productId("Hack"))!!.data
        assertEquals("meat", product.str("category"))

        // The next "Hack" gets them right away.
        clock.now += 1.minutes
        repo.setChecked(id, true)
        repo.complete(listOf(id))
        assertEquals("meat", repo.item(repo.add("Hack")!!.id)!!.category)
    }

    @Test
    fun suggestions_leave_out_waiting_and_never_bought_products() = runTest {
        known("Milch", lastBought = "2026-12-01T10:00:00.000Z")
        known("Mehl", bought = 9, lastBought = "2026-11-01T10:00:00.000Z")
        known("Hafer Milch", bought = 1, lastBought = "2026-12-03T10:00:00.000Z")
        known("Tippfehler", bought = 0, lastBought = null)
        repo.add("Mehl")

        val all = repo.products.first()
        fun names(query: String?) = ShoppingRepository.suggestions(query, kotlinx.coroutines.runBlocking { repo.items.first() }, all).map(ShoppingProduct::name)

        assertEquals(listOf("Hafer Milch", "Milch"), names(null))
        // Prefix first, then by how often it was bought; the quantity is not part of the query.
        assertEquals(listOf("Milch", "Hafer Milch"), names("2 mil"))
        assertEquals(emptyList(), names("tipp"))
    }

    /** What another device or the server's AI wrote, as a pull would store it. */
    private suspend fun arrives(handler: LocalEntityHandler, id: String, vararg fields: Pair<String, String?>, deleted: Boolean = false) {
        val record = handler.get(id)!!
        val patch: Map<String, JsonElement> = fields.associate { (k, v) -> k to (v?.let(::JsonPrimitive) ?: JsonNull) }
        handler.put(record.copy(version = record.version + 1, deleted = deleted, data = JsonObject(record.data + patch)))
    }

    @Test
    fun saving_the_dialog_keeps_what_arrived_while_it_was_open() = runTest {
        val id = repo.add("Quark")!!.id
        val opened = repo.item(id)!!
        arrives(items, id, "category" to "dairy")
        arrives(products, ShoppingText.productId("Quark"), "category" to "dairy")

        repo.update(opened, ItemEdit("Quark", "2", opened.category, null))

        val item = repo.item(id)!!
        assertEquals("2" to "dairy", item.quantity to item.category)
        assertEquals("dairy", products.get(ShoppingText.productId("Quark"))!!.data.str("category"))
    }

    @Test
    fun renaming_onto_a_known_product_takes_its_values() = runTest {
        known("Milch")
        val typo = repo.add("Mlich")!!.id

        repo.update(repo.item(typo)!!, ItemEdit("Milch", null, null, null))

        val item = repo.item(typo)!!
        assertEquals("Milch" to "dairy", item.name to item.category)
        assertEquals("dairy", products.get(ShoppingText.productId("Milch"))!!.data.str("category"))
    }

    @Test
    fun clearing_while_renaming_only_clears_the_entry() = runTest {
        known("Milch")
        val typo = repo.add("Mlich")!!.id
        repo.update(repo.item(typo)!!, ItemEdit("Mlich", null, "drinks", null))

        repo.update(repo.item(typo)!!, ItemEdit("Milch", null, null, null))

        assertNull(repo.item(typo)!!.category)
        assertEquals("dairy", products.get(ShoppingText.productId("Milch"))!!.data.str("category"))
    }

    @Test
    fun renaming_teaches_an_unknown_product_what_the_entry_has() = runTest {
        known("Milch", category = null)
        val typo = repo.add("Mlich")!!.id
        repo.update(repo.item(typo)!!, ItemEdit("Mlich", null, "dairy", null))

        repo.update(repo.item(typo)!!, ItemEdit("Milch", null, "dairy", null))

        assertEquals("dairy", products.get(ShoppingText.productId("Milch"))!!.data.str("category"))
    }

    @Test
    fun a_deleted_product_comes_back_empty() = runTest {
        known("Milch")
        val id = ShoppingText.productId("Milch")
        arrives(products, id, "deletedAt" to "2026-12-02T10:00:00.000Z", deleted = true)

        val item = repo.item(repo.add("milch")!!.id)!!

        assertEquals("milch" to null, item.name to item.category)
        val product = products.get(id)!!
        assertEquals(false, product.deleted)
        assertEquals(0, product.data.long("purchaseCount"))
        assertNull(product.data.str("category"))
        // Sent on the tombstone's version, so the server revives it instead of keeping the old values.
        assertEquals(listOf<Long?>(6), db.outboxDao().all().filter { it.entityType == PRODUCT_TYPE }.map { it.baseVersion })
    }

    @Test
    fun checking_writes_the_time_and_unchecking_clears_it() = runTest {
        val id = repo.add("Eier")!!.id
        repo.setChecked(id, true)
        assertEquals("2026-12-05T10:00:00.000Z", repo.item(id)!!.checkedAt)
        repo.setChecked(id, false)
        assertNull(repo.item(id)!!.checkedAt)
        assertEquals(PRODUCT_TYPE, db.outboxDao().all().map { it.entityType }.sorted().last())
    }

    private suspend fun product(name: String) = repo.products.first().single { it.id == ShoppingText.productId(name) }

    @Test
    fun a_product_renamed_in_place_keeps_its_id() = runTest {
        known("Milch", icon = "<svg/>")
        repo.updateProduct(product("Milch"), "MILCH ", "drinks")

        val p = product("Milch")
        assertEquals("MILCH" to "drinks", p.name to p.category)
        assertEquals(listOf(PRODUCT_TYPE), db.outboxDao().all().map { it.entityType })
    }

    @Test
    fun a_category_chosen_for_a_product_sorts_its_waiting_entries() = runTest {
        known("Milch", category = null)
        val waiting = repo.add("Milch")!!.id

        repo.updateProduct(product("Milch"), "Milch", "dairy")

        assertEquals("dairy", repo.item(waiting)!!.category)
        assertEquals(1, db.outboxDao().all().map { it.batchId }.distinct().size)
    }

    @Test
    fun a_product_renamed_to_a_new_name_moves_with_everything_and_takes_the_list_along() = runTest {
        known("Mlich", category = "dairy", bought = 2, icon = "<svg/>")
        val waiting = repo.add("mlich")!!.id

        repo.updateProduct(product("Mlich"), "Milch", "dairy")

        assertTrue(products.get(ShoppingText.productId("Mlich"))!!.deleted)
        val moved = product("Milch")
        assertEquals(listOf("Milch", "dairy", "<svg/>"), listOf(moved.name, moved.category, moved.icon))
        assertEquals(2, moved.purchaseCount)
        assertEquals("2026-12-01T10:00:00.000Z", moved.lastPurchasedAt)
        assertEquals("Milch", repo.item(waiting)!!.name)
        // One push.
        assertEquals(1, db.outboxDao().all().map { it.batchId }.distinct().size)
    }

    @Test
    fun a_product_renamed_onto_a_known_one_merges_into_it() = runTest {
        known("Mlich", category = "drinks", bought = 2, lastBought = "2026-12-03T10:00:00.000Z", icon = "<svg id=\"old\"/>", lastStore = "s1")
        known("Milch", category = null, bought = 5, lastBought = "2026-11-01T10:00:00.000Z", icon = null)

        // Category untouched: the target has none, so the old one's comes along.
        repo.updateProduct(product("Mlich"), "Milch", "drinks")

        val merged = product("Milch")
        assertEquals(7, merged.purchaseCount)
        assertEquals("2026-12-03T10:00:00.000Z", merged.lastPurchasedAt)
        assertEquals("s1", merged.lastStoreId)
        assertEquals("drinks", merged.category)
        assertEquals("<svg id=\"old\"/>", merged.icon)
        assertTrue(products.get(ShoppingText.productId("Mlich"))!!.deleted)
    }

    @Test
    fun merging_keeps_the_target_s_category_and_icon_unless_the_user_picked_one() = runTest {
        known("Mlich", category = "drinks", icon = "<svg id=\"old\"/>")
        known("Milch", category = "dairy", icon = "<svg id=\"new\"/>")

        repo.updateProduct(product("Mlich"), "Milch", "drinks")
        assertEquals("dairy" to "<svg id=\"new\"/>", product("Milch").let { it.category to it.icon })

        known("Quark", category = "drinks")
        known("Topfen", category = "pantry")
        repo.updateProduct(product("Quark"), "Topfen", "dairy")
        assertEquals("dairy", product("Topfen").category)
    }

    @Test
    fun renaming_onto_a_name_already_on_the_list_drops_the_old_entry() = runTest {
        known("Mlich")
        known("Milch")
        val typo = repo.add("Mlich")!!.id
        val milk = repo.add("Milch")!!.id

        repo.updateProduct(product("Mlich"), "Milch", "dairy")

        assertTrue(items.get(typo)!!.deleted)
        assertEquals(listOf(milk), repo.openItems().map { it.id })
    }

    @Test
    fun a_deleted_product_can_be_restored() = runTest {
        known("Milch")
        repo.deleteProduct(ShoppingText.productId("Milch"))
        assertTrue(repo.products.first().isEmpty())
        repo.restoreProduct(ShoppingText.productId("Milch"))
        assertEquals("dairy", product("Milch").category)
    }

    @Test
    fun a_check_off_lingers_can_be_taken_back_and_is_then_put_away() = runTest {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Default)
        try {
            val checkOffs = dev.welles.notes.feature.shopping.data.CheckOffs(repo, 300.milliseconds, scope)
            val milk = repo.add("Milch")!!.id
            val bread = repo.add("Brot")!!.id

            checkOffs.toggle(milk)
            assertEquals(setOf(milk), checkOffs.lingering.value)
            assertNotNull(repo.item(milk)!!.checkedAt)
            // Shown in place while it lingers, then gone.
            assertEquals(listOf("Milch", "Brot"), ShoppingList.groups(repo.items.first(), checkOffs.lingering.value).flatMap { it.second }.map { it.name })

            checkOffs.toggle(milk) // taken back
            assertNull(repo.item(milk)!!.checkedAt)
            assertTrue(checkOffs.lingering.value.isEmpty())

            checkOffs.toggle(bread)
            kotlinx.coroutines.withContext(Dispatchers.Default) { kotlinx.coroutines.delay(800) }
            assertTrue(checkOffs.lingering.value.isEmpty())
            assertTrue(items.get(bread)!!.deleted)
            assertEquals(false, items.get(milk)!!.deleted)
            assertEquals(1, products.get(ShoppingText.productId("Brot"))!!.data.long("purchaseCount"))
            assertEquals(false, checkOffs.undo(bread))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun checks_left_behind_are_put_away_at_start_and_a_tap_on_a_bought_item_does_nothing() = runTest {
        val old = repo.add("Milch")!!.id
        repo.setChecked(old, true)
        clock.now += 2.minutes
        val fresh = repo.add("Brot")!!.id
        repo.setChecked(fresh, true) // still within its minute (another device may be lingering on it)

        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Default)
        try {
            val checkOffs = dev.welles.notes.feature.shopping.data.CheckOffs(repo, 300.milliseconds, scope, clock)
            kotlinx.coroutines.withContext(Dispatchers.Default) { kotlinx.coroutines.delay(300) }
            assertTrue(items.get(old)!!.deleted)
            assertEquals(false, items.get(fresh)!!.deleted)

            checkOffs.toggle(old)
            assertTrue(checkOffs.lingering.value.isEmpty())
        } finally {
            scope.cancel()
        }
    }
}
