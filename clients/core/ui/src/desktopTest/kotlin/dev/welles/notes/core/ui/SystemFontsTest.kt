package dev.welles.notes.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SystemFontsTest {
    private val none = File("/nonexistent")

    @Test
    fun installed_families_resolve_and_unknown_ones_do_not() {
        assertNull(installedFontFamily(""))
        assertNull(installedFontFamily("Keine Schrift 4711"))
        // Every listed family can be used (secondary names are left out), also in other case; the machine may have no fonts.
        installedFontFamilies().forEach { assertNotNull(installedFontFamily(it), it) }
        // Case only for ASCII names: fontconfig folds no other case, and e.g. ß upper-cases to SS.
        installedFontFamilies().firstOrNull { n -> n.all { it.code < 128 } }?.let { name ->
            assertNotNull(installedFontFamily(name))
            assertNotNull(installedFontFamily(" ${name.uppercase()} "))
        }
    }

    @Test
    fun pango_descriptions() {
        assertEquals(listOf("Ubuntu"), SystemFonts.pangoCandidates("'Ubuntu 10'\n"))
        assertEquals(listOf("Noto Sans Bold Italic", "Noto Sans"), SystemFonts.pangoCandidates("'Noto Sans Bold Italic 11'"))
        assertEquals(listOf("Noto Sans SemiBold", "Noto Sans"), SystemFonts.pangoCandidates("'Noto Sans SemiBold 10'"))
        assertEquals(listOf("Inter Ultra-Black", "Inter"), SystemFonts.pangoCandidates("'Inter Ultra-Black 10'"))
        assertEquals(listOf("Ubuntu Mono"), SystemFonts.pangoCandidates("'Ubuntu Mono 13'"))
        assertEquals(listOf("Cantarell", "Noto Sans Bold", "Noto Sans"), SystemFonts.pangoCandidates("'Cantarell, Noto Sans Bold 11'"))
        assertEquals(listOf("Source Sans 3 Semi-Bold", "Source Sans 3"), SystemFonts.pangoCandidates("Source Sans 3 Semi-Bold 10.5"))
        assertEquals(emptyList(), SystemFonts.pangoCandidates("''"))
    }

    @Test
    fun style_word_in_the_family_name_stays_when_installed() {
        val run: (List<String>) -> String? = { cmd -> if (cmd.last() == "font-name") "'Ubuntu Condensed 11'" else "'Hack 10'" }
        val env: (String) -> String? = { mapOf("XDG_CURRENT_DESKTOP" to "GNOME")[it] }
        assertEquals("Ubuntu Condensed", SystemFonts.detect(env, run, none) { it != "Ubuntu" }.sans)
        assertEquals("Ubuntu", SystemFonts.detect(env, run, none) { it != "Ubuntu Condensed" }.sans)
        // The second family of a list when the first is missing.
        val list: (List<String>) -> String? = { cmd -> if (cmd.last() == "font-name") "'Cantarell, Noto Sans 11'" else null }
        assertEquals("Noto Sans", SystemFonts.detect(env, list, none) { it == "Noto Sans" }.sans)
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
