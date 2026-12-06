package dev.welles.notes.feature.shopping

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import dev.welles.notes.feature.shopping.data.BACKFILL_PRODUCT_ICONS
import kotlin.test.Test
import kotlin.test.assertEquals

/** The update to database version 2 copies icons received before out of rawData (same SQLite as the app: bundled). */
class IconBackfillTest {
    @Test
    fun icons_already_received_are_copied_and_nothing_else() {
        val db = BundledSQLiteDriver().open(":memory:")
        try {
            db.execSQL("CREATE TABLE shopping_product (id TEXT PRIMARY KEY NOT NULL, icon TEXT DEFAULT NULL, rawData TEXT NOT NULL)")
            val rows = listOf(
                "drawn" to """{"name":"Milch","icon":"<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 64 64\" />"}""",
                "none" to """{"name":"Brot","icon":null}""",
                "old" to """{"name":"Eier"}""",
                "odd" to """{"name":"Käse","icon":5}""",
                "broken" to """{"name":""",
            )
            for ((id, raw) in rows) {
                db.prepare("INSERT INTO shopping_product (id, rawData) VALUES (?, ?)").use { it.bindText(1, id); it.bindText(2, raw); it.step() }
            }

            db.execSQL(BACKFILL_PRODUCT_ICONS)

            val icons = buildMap {
                db.prepare("SELECT id, icon FROM shopping_product").use { while (it.step()) put(it.getText(0), if (it.isNull(1)) null else it.getText(1)) }
            }
            assertEquals(
                mapOf("drawn" to """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64" />""", "none" to null, "old" to null, "odd" to null, "broken" to null),
                icons,
            )
        } finally {
            db.close()
        }
    }
}
