package dev.welles.notes.feature.shopping

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class ShoppingTextTest {
    @Test
    fun product_ids_match_the_shared_contract() {
        val file = File(System.getProperty("notes.repoRoot") ?: "../..", "api/shopping-product-ids.json")
        val contract = Json.parseToJsonElement(file.readText()).jsonObject
        assertEquals(contract["namespace"]!!.jsonPrimitive.content, ShoppingText.productNamespace.toString())
        for (case in contract["cases"]!!.jsonArray.map { it.jsonObject }) {
            val name = case["name"]!!.jsonPrimitive.content
            assertEquals(case["normalized"]!!.jsonPrimitive.content, ShoppingText.normalize(name), name)
            assertEquals(case["id"]!!.jsonPrimitive.content, ShoppingText.productId(name), name)
        }
    }

    @Test
    fun quantity_is_split_off_like_on_the_server() {
        assertEquals("2" to "Milch", ShoppingText.split("2 Milch"))
        assertEquals("500 g" to "Hack", ShoppingText.split(" 500 g  Hack "))
        assertEquals("1,5 l" to "Wasser", ShoppingText.split("1,5 l Wasser"))
        assertEquals("200ml" to "Schmand", ShoppingText.split("200ml Schmand"))
        assertEquals("2 EL" to "Senf", ShoppingText.split("2 EL Senf"))
        assertEquals("3 Zehen" to "Knoblauch", ShoppingText.split("3 Zehen Knoblauch"))
        assertEquals("2" to "El Tony Mate", ShoppingText.split("2 El Tony Mate"))
        assertEquals("2" to "Elstar", ShoppingText.split("2 Elstar"))
        assertEquals(null to "7Up", ShoppingText.split("7Up"))
        assertEquals(null to "Milch", ShoppingText.split("Milch"))
    }
}
