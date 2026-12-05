package dev.welles.notes.feature.shopping

import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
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
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest

@Database(entities = [OutboxEntry::class, ShoppingItemEntity::class, ShoppingProductEntity::class, ShoppingStoreEntity::class], version = 1, exportSchema = false)
abstract class TestShoppingDatabase : RoomDatabase() {
    abstract fun outboxDao(): OutboxDao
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

    @AfterTest
    fun close() = db.close()

    /** A product as the server knows it (bought before, category and emoji filled in). */
    private suspend fun known(name: String, category: String? = "dairy", emoji: String? = "🥛", bought: Long = 3, lastBought: String? = "2026-12-01T10:00:00.000Z") {
        val id = ShoppingText.productId(name)
        products.put(
            LocalRecord(
                id, 5, false,
                jsonOf(
                    "id" to id, "createdAt" to "2026-11-01T10:00:00.000Z", "modifiedAt" to "2026-12-01T10:00:00.000Z", "deletedAt" to null,
                    "version" to 5, "name" to name, "category" to category, "emoji" to emoji,
                    "purchaseCount" to bought, "lastPurchasedAt" to lastBought, "lastStoreId" to null,
                ),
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
    fun a_known_product_brings_its_name_category_and_emoji() = runTest {
        known("Milch")
        val id = assertNotNull(repo.add("milch")).id
        val item = repo.item(id)!!
        assertEquals("Milch", item.name)
        assertEquals("dairy", item.category)
        assertEquals("🥛", item.emoji)
        assertEquals(listOf(ITEM_TYPE), db.outboxDao().all().map { it.entityType })
    }

    @Test
    fun completing_puts_checked_items_away_and_counts_them_as_bought() = runTest {
        known("Milch")
        val milk = repo.add("Milch")!!.id
        val bread = repo.add("Brot")!!.id
        repo.add("Butter")
        clock.now += 1.minutes
        repo.setChecked(milk, true)
        repo.setChecked(bread, true)

        assertEquals(2, repo.complete())

        assertTrue(items.get(milk)!!.deleted)
        assertTrue(items.get(bread)!!.deleted)
        assertEquals(listOf("Butter"), repo.openItems().map { it.name })
        val milkProduct = products.get(ShoppingText.productId("Milch"))!!.data
        assertEquals(4, milkProduct.long("purchaseCount"))
        assertEquals("2026-12-05T10:01:00.000Z", milkProduct.str("lastPurchasedAt"))
        assertEquals(1, products.get(ShoppingText.productId("Brot"))!!.data.long("purchaseCount"))
        assertEquals(0, repo.complete())
    }

    @Test
    fun editing_teaches_the_product_category_and_emoji() = runTest {
        val id = repo.add("Hack")!!.id
        repo.update(id, ItemEdit("Hack", "500 g", "meat", "🥩", null))

        val item = repo.item(id)!!
        assertEquals("500 g", item.quantity)
        assertEquals("meat", item.category)
        val product = products.get(ShoppingText.productId("Hack"))!!.data
        assertEquals("meat", product.str("category"))
        assertEquals("🥩", product.str("emoji"))

        // The next "Hack" gets them right away.
        clock.now += 1.minutes
        repo.setChecked(id, true)
        repo.complete()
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

    @Test
    fun checking_writes_the_time_and_unchecking_clears_it() = runTest {
        val id = repo.add("Eier")!!.id
        repo.setChecked(id, true)
        assertEquals("2026-12-05T10:00:00.000Z", repo.item(id)!!.checkedAt)
        repo.setChecked(id, false)
        assertNull(repo.item(id)!!.checkedAt)
        assertEquals(PRODUCT_TYPE, db.outboxDao().all().map { it.entityType }.sorted().last())
    }
}
