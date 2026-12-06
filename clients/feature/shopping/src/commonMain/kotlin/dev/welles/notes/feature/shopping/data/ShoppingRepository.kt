package dev.welles.notes.feature.shopping.data

import dev.welles.notes.core.data.LocalStore
import dev.welles.notes.core.data.jsonOf
import dev.welles.notes.core.model.SyncTime
import dev.welles.notes.feature.shopping.ShoppingText
import kotlin.time.Clock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** What the item dialog shows and saves. Category and emoji are also remembered for the product. */
data class ItemEdit(val name: String, val quantity: String?, val category: String?, val emoji: String?, val storeId: String?)

data class AddResult(val id: String, val existed: Boolean)

/**
 * Shopping list operations, the same rules as the web (`ShoppingService.cs`). Every write goes through [LocalStore]
 * (raw JSON merge + outbox). Category and emoji are never guessed here: the server's AI fills empty ones.
 */
class ShoppingRepository(
    private val itemDao: ShoppingItemDao,
    private val productDao: ShoppingProductDao,
    storeDao: ShoppingStoreDao,
    private val store: LocalStore,
    private val clock: Clock = Clock.System,
) {
    val items: Flow<List<ShoppingItem>> = itemDao.observeAll().map { l -> l.map { it.toModel() } }
    val stores: Flow<List<ShoppingStore>> = storeDao.observeAll().map { l -> l.map { it.toModel() } }
    val products: Flow<List<ShoppingProduct>> = productDao.observeAll().map { l -> l.map { it.toModel() } }

    /** A second add (the screen, an assistant) waits for the first, so the same product is never listed twice. */
    private val adding = Mutex()

    suspend fun item(id: String): ShoppingItem? = itemDao.get(id)?.takeIf { it.deletedAt == null }?.toModel()
    suspend fun openItems(): List<ShoppingItem> = itemDao.all().map { it.toModel() }.filter { !it.checked }

    /**
     * Adds "2 Milch" (for [storeId] or any shop) with what is known about the product. Returns the existing entry
     * if the product is already waiting on the list; a quantity typed for it replaces its quantity.
     * With [split] false the input is the name as it is (a suggestion such as "7 Up").
     */
    suspend fun add(input: String, storeId: String? = null, split: Boolean = true): AddResult? = adding.withLock { addLocked(input, storeId, split) }

    private suspend fun addLocked(input: String, storeId: String?, split: Boolean): AddResult? {
        val (quantity, name) = if (split) ShoppingText.split(input) else null to ShoppingText.clean(input)
        if (name.isEmpty()) return null
        val productId = ShoppingText.productId(name)

        val waiting = itemDao.all().firstOrNull { it.checkedAt == null && ShoppingText.productId(it.name) == productId }
        if (waiting != null) {
            if (quantity != null && quantity != waiting.quantity) store.change(ITEM_TYPE, waiting.id, mapOf("quantity" to JsonPrimitive(quantity)))
            return AddResult(waiting.id, existed = true)
        }

        val product = productDao.get(productId)
        val known = product?.takeIf { it.deletedAt == null }
        val id = store.batch {
            val id = create(
                ITEM_TYPE,
                jsonOf(
                    "name" to (known?.name ?: name),
                    "quantity" to quantity,
                    "category" to known?.category,
                    "emoji" to known?.emoji,
                    "storeId" to storeId,
                    "checkedAt" to null,
                ),
            )
            if (known == null) {
                val data = jsonOf(
                    "name" to name, "category" to null, "emoji" to null,
                    "purchaseCount" to 0, "lastPurchasedAt" to null, "lastStoreId" to null,
                )
                if (product == null) create(PRODUCT_TYPE, data, id = productId) else change(PRODUCT_TYPE, productId, data)
            }
            id
        }
        return AddResult(id, existed = false)
    }

    /**
     * Saves the dialog. Category and emoji also go to the product, so the next "Milch" gets them right away.
     * Only what differs from [current] (the entry as the dialog opened with it) counts as changed: values that arrived
     * meanwhile, such as the server's category and emoji, are not overwritten with the empty ones the dialog showed.
     */
    suspend fun update(current: ShoppingItem, edit: ItemEdit) {
        val id = current.id
        if (itemDao.get(id).let { it == null || it.deletedAt != null }) return
        val name = ShoppingText.clean(edit.name).ifEmpty { current.name }
        val quantity = edit.quantity?.trim()?.ifEmpty { null }
        val emoji = edit.emoji?.trim()?.ifEmpty { null }

        val data = linkedMapOf<String, JsonElement>()
        if (name != current.name) data["name"] = JsonPrimitive(name)
        if (quantity != current.quantity) data["quantity"] = quantity.json()
        if (edit.category != current.category) data["category"] = edit.category.json()
        if (emoji != current.emoji) data["emoji"] = emoji.json()
        if (edit.storeId != current.storeId) data["storeId"] = edit.storeId.json()

        val productId = ShoppingText.productId(name)
        val product = productDao.get(productId)
        val remember = linkedMapOf<String, JsonElement>()
        if (product == null || product.deletedAt != null) {
            remember += jsonOf(
                "name" to name, "category" to edit.category, "emoji" to emoji,
                "purchaseCount" to 0, "lastPurchasedAt" to null, "lastStoreId" to null,
            )
        } else {
            // The product learns what the user changed in this edit. After a rename the two fill each other's gaps,
            // but an untouched value never overrides what the product learned since.
            val renamed = "name" in data
            fun merge(field: String, value: String?, known: String?) {
                if (field in data) {
                    // Cleared together with a rename: only this entry loses it, the product keeps what it knows.
                    if (value != known && !(renamed && value == null)) remember[field] = value.json()
                } else if (renamed && value == null && known != null) data[field] = JsonPrimitive(known)
                else if (renamed && value != null && known == null) remember[field] = JsonPrimitive(value)
            }
            merge("category", edit.category, product.category)
            merge("emoji", emoji, product.emoji)
        }
        if (data.isEmpty() && (product != null && product.deletedAt == null) && remember.isEmpty()) return
        store.batch {
            if (data.isNotEmpty()) change(ITEM_TYPE, id, data)
            if (remember.isNotEmpty()) {
                if (product == null) create(PRODUCT_TYPE, JsonObject(remember), id = productId) else change(PRODUCT_TYPE, productId, remember)
            }
        }
    }

    suspend fun setChecked(id: String, checked: Boolean) {
        val current = itemDao.get(id)?.takeIf { it.deletedAt == null } ?: return
        if (checked == (current.checkedAt != null)) return
        store.change(ITEM_TYPE, id, mapOf("checkedAt" to if (checked) JsonPrimitive(SyncTime.now(clock)) else JsonNull))
    }

    /**
     * "Icon neu zeichnen": the product forgets its icon and the server draws a new one. Sent on the version this
     * device knows: if the server has drawn a newer one meanwhile, that one stays.
     */
    suspend fun clearIcon(name: String) {
        val id = ShoppingText.productId(name)
        val product = productDao.get(id)?.takeIf { it.deletedAt == null && it.icon != null } ?: return
        store.change(PRODUCT_TYPE, product.id, mapOf("icon" to JsonNull))
    }

    suspend fun delete(id: String) = store.delete(ITEM_TYPE, id)
    suspend fun restore(id: String) = store.restore(ITEM_TYPE, id)

    /**
     * Ends the shopping trip: checked items leave the list and count as bought for their product
     * (feeds "last bought" and the ranking of suggestions). Returns how many were put away.
     */
    suspend fun complete(): Int {
        val done = itemDao.all().filter { it.checkedAt != null }
        if (done.isEmpty()) return 0
        val products = productDao.allIncludingDeleted().associateBy { it.id }
        store.batch {
            for (item in done) delete(ITEM_TYPE, item.id)
            for ((productId, group) in done.groupBy { ShoppingText.productId(it.name) }) {
                val last = group.maxBy { SyncTime.parse(it.checkedAt!!) }
                val product = products[productId]
                val alive = product != null && product.deletedAt == null
                val previous = product?.lastPurchasedAt
                val lastPurchased = if (previous != null && SyncTime.parse(previous) > SyncTime.parse(last.checkedAt!!)) previous else last.checkedAt
                val data = linkedMapOf(
                    "purchaseCount" to JsonPrimitive((if (alive) product.purchaseCount else 0) + 1),
                    "lastPurchasedAt" to lastPurchased.json(),
                    "lastStoreId" to last.storeId.json(),
                )
                if (!alive) {
                    data["name"] = JsonPrimitive(last.name)
                    data["category"] = last.category.json()
                    data["emoji"] = last.emoji.json()
                }
                if (product == null) create(PRODUCT_TYPE, JsonObject(data), id = productId) else change(PRODUCT_TYPE, productId, data)
            }
        }
        return done.size
    }

    private fun String?.json(): JsonElement = this?.let(::JsonPrimitive) ?: JsonNull

    companion object {
        /**
         * Products for the input: without a query the most recently bought ones, otherwise matching names (prefix
         * first, then frequent ones). Products already waiting on the list and ones never bought are left out.
         */
        fun suggestions(query: String?, items: List<ShoppingItem>, products: List<ShoppingProduct>, limit: Int = 12): List<ShoppingProduct> {
            val waiting = items.filter { !it.checked }.map { ShoppingText.productId(it.name) }.toSet()
            // Only what was actually bought once: typos that never made it into the trolley do not come back.
            val candidates = products.filter { !it.deleted && it.purchaseCount > 0 && it.id !in waiting }
            val q = query?.takeIf { it.isNotBlank() }?.let { ShoppingText.normalize(ShoppingText.split(it).second) }
            if (q == null) {
                return candidates.filter { it.lastPurchasedAt != null }
                    .sortedWith(compareByDescending<ShoppingProduct> { SyncTime.parse(it.lastPurchasedAt!!) }.thenByDescending { it.purchaseCount })
                    .take(limit)
            }
            return candidates
                .map { it to ShoppingText.normalize(it.name) }
                .filter { (_, name) -> q in name }
                .sortedWith(
                    compareByDescending<Pair<ShoppingProduct, String>> { (_, name) -> name.startsWith(q) }
                        .thenByDescending { it.first.purchaseCount }
                        .thenByDescending { it.first.lastPurchasedAt?.let(SyncTime::parse) }
                        .thenBy { it.second },
                )
                .take(limit)
                .map { it.first }
        }
    }
}
