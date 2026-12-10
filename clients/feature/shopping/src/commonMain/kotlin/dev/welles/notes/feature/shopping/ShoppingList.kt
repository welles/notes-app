package dev.welles.notes.feature.shopping

import dev.welles.notes.feature.shopping.data.ShoppingItem
import dev.welles.notes.feature.shopping.data.ShoppingProduct
import dev.welles.notes.feature.shopping.data.ShoppingStore

/** How the list is shown, the same in the app and the widget. */
object ShoppingList {
    /** Server capability: it draws icons for the products on the list. */
    const val CAPABILITY_ICONS = "shopping.icons"

    /** A deleted or unknown shop counts as "any shop". */
    fun storeOf(item: ShoppingItem, stores: List<ShoppingStore>): String? = item.storeId?.takeIf { id -> stores.any { it.id == id } }

    /** The selected shop if it still exists; otherwise all. */
    fun selected(store: String?, stores: List<ShoppingStore>): String? = store?.takeIf { s -> stores.any { it.id == s } }

    /** Items of the view of [store] (null = all): in a shop's view its items plus those for any shop. */
    fun visible(items: List<ShoppingItem>, stores: List<ShoppingStore>, store: String?): List<ShoppingItem> {
        val shop = selected(store, stores)
        return items.filter { shop == null || storeOf(it, stores).let { s -> s == null || s == shop } }
    }

    /**
     * Waiting items grouped by category: none first, then the supermarket order; within a group as added. Items just
     * checked here ([lingering]) keep their place; other checked ones are not shown.
     */
    fun groups(items: List<ShoppingItem>, lingering: Set<String> = emptySet()): List<Pair<String?, List<ShoppingItem>>> =
        items.filter { !it.checked || it.id in lingering }
            .groupBy { ShoppingCategories.known(it.category) }
            .toList()
            .sortedBy { (key, _) -> ShoppingCategories.order(key) }

    /** The icon of each item's product (the product is the item's name), by item id; items without one are left out. */
    fun icons(items: List<ShoppingItem>, products: List<ShoppingProduct>): Map<String, String> {
        val byProduct = products.filter { !it.deleted && it.icon != null }.associate { it.id to it.icon!! }
        if (byProduct.isEmpty()) return emptyMap()
        return items.mapNotNull { item -> byProduct[ShoppingText.productId(item.name)]?.let { item.id to it } }.toMap()
    }
}
