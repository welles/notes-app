package dev.welles.notes.desktop

import dev.welles.notes.app.NotesDatabase
import dev.welles.notes.core.desktop.DesktopDirs
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** Existing installs keep their data and login: Stickies' directories, keyring entry, socket and WM_CLASS never change. */
class StickiesDesktopTest {
    @Test
    fun identity_unchanged() {
        val spec = StickiesDesktop
        assertEquals("notes", spec.wmClass)
        assertEquals(System.getenv("NOTES_SOCKET_NAME") ?: "notes.sock", spec.socketName)
        assertEquals("desktop", spec.clientPlatform)
        assertEquals(listOf("application", "dev.welles.notes", "key", "server"), spec.secretAttributes)
        assertEquals("Stickies (https://n.example)", spec.secretLabel("https://n.example"))
        val dirs = DesktopDirs.of(spec.id, env = { mapOf("XDG_DATA_HOME" to "/d", "XDG_CONFIG_HOME" to "/c")[it] }, home = "/h")
        assertEquals(File("/d/notes"), dirs.data)
        assertEquals(File("/c/notes"), dirs.config)
        val fallback = DesktopDirs.of(spec.id, env = { null }, home = "/h")
        assertEquals(File("/h/.local/share/notes"), fallback.data)
        assertEquals(File("/h/.config/notes"), fallback.config)
        assertEquals("notes.db", NotesDatabase.FILE_NAME)
        assertNotNull(StickiesDesktopTest::class.java.getResourceAsStream(spec.iconResource), "icon ${spec.iconResource}")
    }
}
