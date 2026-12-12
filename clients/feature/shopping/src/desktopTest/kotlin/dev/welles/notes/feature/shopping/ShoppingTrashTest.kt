package dev.welles.notes.feature.shopping

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.welles.notes.core.data.LocalStore
import dev.welles.notes.core.data.RoomTransactionRunner
import dev.welles.notes.core.data.Trash
import dev.welles.notes.core.data.TrashRestore
import dev.welles.notes.core.data.TrashSource
import dev.welles.notes.core.data.str
import dev.welles.notes.feature.shopping.data.ITEM_TYPE
import dev.welles.notes.feature.shopping.data.PRODUCT_TYPE
import dev.welles.notes.feature.shopping.data.ShoppingItemHandler
import dev.welles.notes.feature.shopping.data.ShoppingProductHandler
import dev.welles.notes.feature.shopping.data.ShoppingRepository
import dev.welles.notes.feature.shopping.data.ShoppingStoreHandler
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest

/** The shopping app's trash: same rules as the server (nothing bought, a product on the list once). */
class ShoppingTrashTest {
    private val clock = object : Clock {
        override fun now() = Instant.parse("2026-12-05T10:00:00Z")
    }
    private val db = Room.inMemoryDatabaseBuilder<TestShoppingDatabase>()
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.IO)
        .build()
    private val store = LocalStore(
        listOf(ShoppingItemHandler(db.itemDao()), ShoppingProductHandler(db.productDao()), ShoppingStoreHandler(db.storeDao())),
        db.outboxDao(), RoomTransactionRunner(db), clock,
    )
    private val repo = ShoppingRepository(db.itemDao(), db.productDao(), db.storeDao(), store, clock)
    private val trash = Trash(store, listOf(shoppingItemTrash(db.itemDao()), TrashSource(PRODUCT_TYPE, "Produkt", { it.str("name") ?: "" })), clock)

    @AfterTest
    fun close() = db.close()

    @Test
    fun deleted_entries_are_listed_but_bought_ones_not() = runTest {
        val milk = assertNotNull(repo.add("2 Milch")).id
        val bread = assertNotNull(repo.add("Brot")).id
        repo.setChecked(bread, true)
        repo.complete(listOf(bread))
        repo.delete(milk)

        val entry = trash.entries().first().single()
        assertEquals(listOf("Eintrag", "Milch", "2"), listOf(entry.kind, entry.title, entry.detail))
        assertEquals(null, entry.context)
        assertEquals(TrashRestore.Restored, trash.restore(ITEM_TYPE, milk))
        assertEquals(listOf(milk), repo.items.first().map { it.id })
    }

    @Test
    fun an_entry_whose_product_is_on_the_list_again_stays_in_the_trash() = runTest {
        val old = assertNotNull(repo.add("Milch")).id
        repo.delete(old)
        val again = assertNotNull(repo.add("milch")).id

        assertEquals(TrashRestore.Blocked("Milch steht schon auf der Liste"), trash.restore(ITEM_TYPE, old))
        assertEquals(listOf(again), repo.items.first().map { it.id })

        repo.delete(again)
        assertEquals(TrashRestore.Restored, trash.restore(ITEM_TYPE, old))
    }
}
