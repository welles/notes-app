package dev.welles.notes.feature.tasks

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import dev.welles.notes.feature.tasks.data.BACKFILL_INPUTS
import kotlin.test.Test
import kotlin.test.assertEquals

/** Database update v3: quick entries an older version already received move into the columns, as the handler reads them. */
class InputBackfillTest {
    @Test
    fun inputs_already_received_are_copied_and_nothing_else() {
        val db = BundledSQLiteDriver().open(":memory:")
        try {
            db.execSQL("CREATE TABLE tasks_task (id TEXT PRIMARY KEY NOT NULL, input TEXT DEFAULT NULL, inputPending INTEGER NOT NULL DEFAULT 0, rawData TEXT NOT NULL)")
            val rows = listOf(
                "pending" to """{"title":"A","input":"P1 heute A","inputPending":true}""",
                "read" to """{"title":"B","input":"morgen B","inputPending":false}""",
                "noFlag" to """{"title":"C","input":"C"}""",
                "flagWithoutInput" to """{"title":"D","inputPending":true}""",
                "blank" to """{"title":"E","input":"  ","inputPending":true}""",
                "number" to """{"title":"F","input":5,"inputPending":true}""",
                "textFlag" to """{"title":"G","input":"G","inputPending":"true"}""",
                "broken" to """{"title":""",
            )
            for ((id, raw) in rows) {
                db.prepare("INSERT INTO tasks_task (id, rawData) VALUES (?, ?)").use { it.bindText(1, id); it.bindText(2, raw); it.step() }
            }

            db.execSQL(BACKFILL_INPUTS)

            val read = buildMap {
                db.prepare("SELECT id, input, inputPending FROM tasks_task").use {
                    while (it.step()) put(it.getText(0), (if (it.isNull(1)) null else it.getText(1)) to (it.getLong(2) == 1L))
                }
            }
            assertEquals(
                mapOf(
                    "pending" to ("P1 heute A" to true), "read" to ("morgen B" to false), "noFlag" to ("C" to false),
                    "flagWithoutInput" to (null to false), "blank" to (null to false), "number" to (null to false),
                    "textFlag" to ("G" to false), "broken" to (null to false),
                ),
                read,
            )
        } finally {
            db.close()
        }
    }
}
