package dev.welles.notes.feature.shopping

import dev.welles.notes.feature.shopping.data.ShoppingItem
import dev.welles.notes.feature.shopping.data.ShoppingProduct
import dev.welles.notes.feature.shopping.data.ShoppingStore
import kotlin.test.Test
import kotlin.test.assertEquals

class ShoppingListTest {
    private fun item(name: String, category: String? = null, store: String? = null, checked: Boolean = false) =
        ShoppingItem(name, name, null, category, store, if (checked) "2026-12-05T10:00:00.000Z" else null, "2026-12-05T09:00:00.000Z")

    private val stores = listOf(ShoppingStore("edeka", "Edeka", null, 0.0), ShoppingStore("aldi", "Aldi", null, 1.0))

    @Test
    fun `uncategorised first, then the supermarket order, checked ones left out`() {
        val items = listOf(item("Brot", "bakery"), item("Äpfel", "produce"), item("Schrauben"), item("Milch", "dairy", checked = true))

        val groups = ShoppingList.groups(items)

        assertEquals(listOf(null, "produce", "bakery"), groups.map { it.first })
        assertEquals(listOf("Schrauben", "Äpfel", "Brot"), groups.flatMap { it.second }.map { it.name })
    }

    @Test
    fun `an item just checked here keeps its place`() {
        val items = listOf(item("Brot", "bakery"), item("Milch", "dairy", checked = true), item("Käse", "dairy", checked = true))

        val groups = ShoppingList.groups(items, lingering = setOf("Milch"))

        assertEquals(listOf("Brot", "Milch"), groups.flatMap { it.second }.map { it.name })
    }

    @Test
    fun `a shop's view shows its items and those for any shop`() {
        val items = listOf(item("Milch", store = "edeka"), item("Brot", store = "aldi"), item("Eier"), item("Käse", store = "weg"))

        assertEquals(listOf("Milch", "Eier", "Käse"), ShoppingList.visible(items, stores, "edeka").map { it.name })
        assertEquals(4, ShoppingList.visible(items, stores, null).size)
        // A deleted shop counts as all.
        assertEquals(4, ShoppingList.visible(items, stores, "weg").size)
    }

    @Test
    fun `an item shows the icon of the product of its name`() {
        fun product(name: String, icon: String?, deleted: Boolean = false) =
            ShoppingProduct(ShoppingText.productId(name), name, null, 1, null, null, deleted, icon)
        val items = listOf(item(" milch "), item("Brot"), item("Eier"))
        val products = listOf(product("Milch", "<svg/>"), product("Brot", null), product("Eier", "<svg/>", deleted = true))

        assertEquals(mapOf(" milch " to "<svg/>"), ShoppingList.icons(items, products))
    }
}
