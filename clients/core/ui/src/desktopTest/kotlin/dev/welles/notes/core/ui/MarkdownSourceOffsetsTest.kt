package dev.welles.notes.core.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class MarkdownSourceOffsetsTest {
    private val samples = listOf(
        "",
        "Text",
        "# Titel\nund weiter",
        "- Localization\n- Update auf Angular 22\n\n===>",
        "  - eingerückt\n1. eins\n- [ ] offen\n- [x] erledigt",
        "**fett** und *kursiv* und ~~weg~~ und `Code`",
        "[Link](https://example.org) und https://example.org/bare",
        "\\*kein\\* fett",
        "über\n---\nunter",
        "Bild ![Foto](https://example.org/a.png) und ![](https://example.org/b.png)",
        "[Titel](idea:01J0000000000000000000000)",
    )

    @Test
    fun one_source_position_per_rendered_position() {
        for (s in samples) {
            val offsets = markdownSourceOffsets(s)
            assertEquals(markdownAnnotated(s).length + 1, offsets.size, s)
            assertEquals(offsets.sorted(), offsets.toList(), "in order: $s")
            assert(offsets.all { it in 0..s.length }) { s }
        }
    }

    /** The source position under the rendered character [char] (its first occurrence). */
    private fun at(source: String, char: String): Int {
        val rendered = markdownAnnotated(source).text
        return markdownSourceOffsets(source)[rendered.indexOf(char)]
    }

    @Test
    fun clicks_land_on_the_same_text_in_the_source() {
        val s = "- Localization\n- Update auf Angular 22\n- **Testabdeckung**\n\n# Kopf `x` Ende"
        for (word in listOf("Localization", "Angular", "Testabdeckung", "Kopf", "x", "Ende")) {
            assertEquals(s.indexOf(word), at(s, word), word)
        }
        // Escapes: the backslashes are not shown, the text after them still lands on itself.
        val escaped = "Kostet 5\\. Mal \\*mehr\\* als gedacht, siehe unten"
        for (word in listOf("Mal", "mehr", "unten")) assertEquals(escaped.indexOf(word), at(escaped, word), word)
        assertEquals(escaped.indexOf("\\*") + 1, at(escaped, "*"))
        // On a list marker: the start of the item's text.
        assertEquals(2, markdownSourceOffsets(s)[0])
        // After the last character: the end.
        assertEquals(s.length, markdownSourceOffsets(s).last())
        // The end of a line (its line break): the end of that line in the source.
        val rendered = markdownAnnotated(s).text
        assertEquals(s.indexOf('\n'), markdownSourceOffsets(s)[rendered.indexOf('\n')])
    }
}
