package dev.welles.notes.app

import dev.welles.notes.core.data.checkDatabaseVersion
import androidx.room.Room
import java.io.File
import kotlinx.coroutines.Dispatchers

/** Stickies' database in [dataDir] (the desktop app passes `$XDG_DATA_HOME/notes`). */
fun desktopDatabaseModule(dataDir: File) = databaseModule(
    builder = {
        val file = File(dataDir, NotesDatabase.FILE_NAME)
        checkDatabaseVersion(file.absolutePath, NotesDatabase.VERSION)
        Room.databaseBuilder<NotesDatabase>(file.absolutePath)
    },
    io = Dispatchers.IO,
)
