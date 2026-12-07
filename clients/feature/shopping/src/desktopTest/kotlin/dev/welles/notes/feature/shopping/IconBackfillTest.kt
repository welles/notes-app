package dev.welles.notes.feature.shopping

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import dev.welles.notes.feature.shopping.data.BACKFILL_PRODUCT_ICONS
import dev.welles.notes.feature.shopping.data.DROP_EMOJI_FROM_RAW_DATA
import kotlin.test.Test
import kotlin.test.assertEquals

/** Database updates that rewrite rawData (same SQLite as the app: bundled): icons out of it (v2), the emoji out of it (v3). */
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

    @Test
    fun the_emoji_leaves_the_kept_json() {
        val db = BundledSQLiteDriver().open(":memory:")
        try {
            for (table in listOf("shopping_item", "shopping_product")) {
                db.execSQL("CREATE TABLE $table (id TEXT PRIMARY KEY NOT NULL, rawData TEXT NOT NULL)")
                val rows = listOf("with" to """{"name":"Milch","emoji":"🥛"}""", "null" to """{"name":"Brot","emoji":null}""", "without" to """{"name":"Eier"}""", "broken" to """{"name":""")
                for ((id, raw) in rows) {
                    db.prepare("INSERT INTO $table (id, rawData) VALUES (?, ?)").use { it.bindText(1, id); it.bindText(2, raw); it.step() }
                }
            }

            DROP_EMOJI_FROM_RAW_DATA.forEach(db::execSQL)

            for (table in listOf("shopping_item", "shopping_product")) {
                val raw = buildMap { db.prepare("SELECT id, rawData FROM $table").use { while (it.step()) put(it.getText(0), it.getText(1)) } }
                assertEquals(
                    mapOf("with" to """{"name":"Milch"}""", "null" to """{"name":"Brot"}""", "without" to """{"name":"Eier"}""", "broken" to """{"name":"""),
                    raw,
                )
            }
        } finally {
            db.close()
        }
    }
}
