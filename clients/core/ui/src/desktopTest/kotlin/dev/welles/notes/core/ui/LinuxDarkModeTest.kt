package dev.welles.notes.core.ui

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LinuxDarkModeTest {
    private val home = createTempDirectory("dark").toFile()

    private fun detect(env: Map<String, String> = emptyMap(), commands: Map<String, String> = emptyMap()) =
        LinuxDarkMode.detect(
            env = { env[it] },
            run = { cmd -> commands.entries.firstOrNull { (key, _) -> cmd.joinToString(" ").contains(key) }?.value },
            configHome = home,
        )

    private val portal = "org.freedesktop.appearance"

    @Test
    fun portal_decides_first() {
        assertEquals(true, detect(commands = mapOf(portal to "(<<uint32 1>>,)\n", "gtk-theme" to "'Mint-Y'")))
        assertEquals(false, detect(commands = mapOf(portal to "(<uint32 2>,)\n", "gtk-theme" to "'Mint-Y-Dark'")))
    }

    @Test
    fun cinnamon_without_portal_preference_uses_its_theme_not_gnomes_default() {
        // Cinnamon leaves GNOME's color-scheme at "default": that must not mean light.
        val cinnamon = mapOf(portal to "(<uint32 0>,)", "org.gnome.desktop.interface" to "'default'", "gtk-theme" to "'Mint-Y-Dark-Orange'")
        assertEquals(true, detect(commands = cinnamon))
        assertEquals(false, detect(commands = cinnamon + ("gtk-theme" to "'Mint-Y-Orange'")))
    }

    @Test
    fun gnome_explicit_preference() {
        assertEquals(true, detect(commands = mapOf("org.gnome.desktop.interface" to "'prefer-dark'")))
        assertEquals(false, detect(commands = mapOf("org.gnome.desktop.interface" to "'prefer-light'")))
    }

    @Test
    fun kde_without_portal_by_name_or_window_colour() {
        val file = File(home, "kdeglobals")
        file.writeText("[General]\nColorScheme=BreezeDark\n")
        assertEquals(true, detect())
        file.writeText("[General]\nColorScheme=Custom\n\n[Colors:Window]\nBackgroundNormal=32,35,38\n")
        assertEquals(true, detect())
        file.writeText("[General]\nColorScheme=BreezeLight\n\n[Colors:Window]\nBackgroundNormal=239,240,241\n")
        assertEquals(false, detect())
    }

    @Test
    fun override_and_nothing_known() {
        assertEquals(true, detect(env = mapOf("NOTES_DARK" to "1"), commands = mapOf(portal to "(<uint32 2>,)")))
        assertNull(detect())
    }
}
