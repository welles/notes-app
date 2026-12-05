package dev.welles.notes.core.data

import androidx.sqlite.driver.bundled.BundledSQLiteDriver

/** Thrown when the local database was written by a newer app version (downgrade is not supported). */
class NewerDatabaseException(val found: Int, val supported: Int) : Exception("Database version $found is newer than $supported")

/** The [NewerDatabaseException] behind a startup error; Koin wraps exceptions from definitions. */
fun Throwable.newerDatabase(): NewerDatabaseException? =
    generateSequence(this) { it.cause }.filterIsInstance<NewerDatabaseException>().firstOrNull()

/**
 * Checks the schema version before Room opens the file, so an older app never crashes on (or wipes) a newer database.
 */
fun checkDatabaseVersion(path: String, supported: Int) {
    val connection = runCatching { BundledSQLiteDriver().open(path) }.getOrNull() ?: return
    try {
        val version = connection.prepare("PRAGMA user_version").use { if (it.step()) it.getLong(0).toInt() else 0 }
        if (version > supported) throw NewerDatabaseException(version, supported)
    } finally {
        connection.close()
    }
}
