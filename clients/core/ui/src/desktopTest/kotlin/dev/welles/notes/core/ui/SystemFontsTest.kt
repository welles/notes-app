package dev.welles.notes.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SystemFontsTest {
    private val none = File("/nonexistent")

    @Test
    fun pango_descriptions() {
        assertEquals("Ubuntu", SystemFonts.pangoFamily("'Ubuntu 10'\n"))
        assertEquals("Noto Sans", SystemFonts.pangoFamily("'Noto Sans Bold Italic 11'"))
        assertEquals("Ubuntu Mono", SystemFonts.pangoFamily("'Ubuntu Mono 13'"))
        assertEquals("Cantarell", SystemFonts.pangoFamily("'Cantarell, Noto Sans 11'"))
        assertEquals("Source Sans 3", SystemFonts.pangoFamily("Source Sans 3 Semi-Bold 10.5"), "a number in the name stays when a size follows")
        assertEquals("Noto Sans", SystemFonts.pangoFamily("'Noto Sans SemiBold 10'"))
        assertEquals("Inter", SystemFonts.pangoFamily("'Inter Ultra-Black 10'"))
        assertNull(SystemFonts.pangoFamily("''"))
    }

    @Test
    fun cinnamon_from_gsettings() {
        val names = SystemFonts.detect(
            env = { mapOf("XDG_CURRENT_DESKTOP" to "X-Cinnamon")[it] },
            run = { cmd ->
                when (cmd.takeLast(2)) {
                    listOf("org.cinnamon.desktop.interface", "font-name") -> "'Ubuntu 10'\n"
                    listOf("org.gnome.desktop.interface", "monospace-font-name") -> "'Hack 10'\n"
                    else -> null
                }
            },
            configHome = none,
        )
        assertEquals(SystemFonts.Names("Ubuntu", "Hack"), names)
    }

    @Test
    fun kde_from_kdeglobals() {
        val dir = createTempDirectory()
        File(dir, "kdeglobals").writeText("[Colors:Window]\nfont=wrong\n[General]\nfixed=Hack,10,-1,5,50,0,0,0,0,0\nfont=Inter,10,-1,5,50,0,0,0,0,0\n[KDE]\n")
        val names = SystemFonts.detect(env = { mapOf("XDG_CURRENT_DESKTOP" to "KDE")[it] }, run = { null }, configHome = dir)
        assertEquals(SystemFonts.Names("Inter", "Hack"), names)
    }

    @Test
    fun fontconfig_fallback_and_override() {
        val fc: (List<String>) -> String? = { cmd -> if (cmd.first() == "fc-match") (if (cmd.last() == "monospace") "DejaVu Sans Mono" else "DejaVu Sans") else null }
        assertEquals(SystemFonts.Names("DejaVu Sans", "DejaVu Sans Mono"), SystemFonts.detect(env = { null }, run = fc, configHome = none))
        val overridden = SystemFonts.detect(env = { mapOf("NOTES_FONT" to "Inter", "XDG_CURRENT_DESKTOP" to "GNOME")[it] }, run = fc, configHome = none)
        assertEquals(SystemFonts.Names("Inter", "DejaVu Sans Mono"), overridden)
    }

    @Test
    fun missing_font_asks_the_next_source() {
        val run: (List<String>) -> String? = { cmd ->
            when {
                cmd.first() == "fc-match" -> if (cmd.last() == "monospace") "DejaVu Sans Mono" else "DejaVu Sans"
                cmd.last() == "font-name" -> "'Cantarell 11'"
                else -> "'Source Code Pro 10'"
            }
        }
        val names = SystemFonts.detect(
            env = { mapOf("NOTES_FONT" to "Typo", "XDG_CURRENT_DESKTOP" to "GNOME")[it] },
            run = run,
            configHome = none,
            installed = { it.startsWith("DejaVu") || it == "Source Code Pro" },
        )
        assertEquals(SystemFonts.Names("DejaVu Sans", "Source Code Pro"), names)
    }

    private fun createTempDirectory(): File = kotlin.io.path.createTempDirectory("fonts").toFile().also { it.deleteOnExit() }
}
