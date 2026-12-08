package dev.welles.notes.feature.tasks

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import dev.welles.notes.feature.tasks.data.BACKFILL_DUE_DATES
import kotlin.test.Test
import kotlin.test.assertEquals

/** Database update v2 (same SQLite as the app: bundled): days an older version already received move into the column. */
class DueDateBackfillTest {
    @Test
    fun days_already_received_are_copied_and_nothing_else() {
        val db = BundledSQLiteDriver().open(":memory:")
        try {
            db.execSQL("CREATE TABLE tasks_task (id TEXT PRIMARY KEY NOT NULL, dueDate TEXT DEFAULT NULL, rawData TEXT NOT NULL)")
            val rows = listOf(
                "day" to """{"title":"Steuer","dueDate":"2027-05-31"}""",
                "none" to """{"title":"A","dueDate":null}""",
                "old" to """{"title":"B"}""",
                "odd" to """{"title":"C","dueDate":"bald"}""",
                "number" to """{"title":"D","dueDate":20270531}""",
                "broken" to """{"title":""",
                "feb30" to """{"title":"E","dueDate":"2027-02-30"}""",
                "month19" to """{"title":"F","dueDate":"2027-19-39"}""",
            )
            for ((id, raw) in rows) {
                db.prepare("INSERT INTO tasks_task (id, rawData) VALUES (?, ?)").use { it.bindText(1, id); it.bindText(2, raw); it.step() }
            }

            db.execSQL(BACKFILL_DUE_DATES)

            val days = buildMap {
                db.prepare("SELECT id, dueDate FROM tasks_task").use { while (it.step()) put(it.getText(0), if (it.isNull(1)) null else it.getText(1)) }
            }
            assertEquals(mapOf("day" to "2027-05-31", "none" to null, "old" to null, "odd" to null, "number" to null, "broken" to null, "feb30" to null, "month19" to null), days)
        } finally {
            db.close()
        }
    }
}
