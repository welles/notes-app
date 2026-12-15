package dev.welles.notes.feature.ideas

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import dev.welles.notes.feature.ideas.data.Idea
import dev.welles.notes.core.model.ItemLink
import dev.welles.notes.feature.ideas.data.IdeaLinks
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class IdeaLinksTest {
    private fun idea(n: Int, title: String, content: String = "", state: String? = null) = Idea(
        id = "0190a5b2-7c3d-7e4f-8a9b-0c1d2e3f4a5$n", contextId = "c", title = title, content = content, state = state,
        icon = null, touchedAt = "2026-12-1${n}T10:00:00.000Z",
    )

    @Test
    fun typing_two_brackets_searches_and_picking_inserts_a_link() {
        val field = TextFieldValue("Siehe [[gar", TextRange(11))
        assertEquals(6 to "gar", IdeaLinks.query(field))
        assertNull(IdeaLinks.query(TextFieldValue("[[a]] b", TextRange(7))))
        assertNull(IdeaLinks.query(TextFieldValue("[[Garten]] b", TextRange(4)))) // inside a link already there
        val garden = idea(1, "Garten")
        val all = listOf(idea(2, "Gartenhaus", state = "released"), garden, idea(3, "Podcast"), idea(4, "Gartenparty"))
        assertEquals(listOf("Garten", "Gartenhaus"), IdeaLinks.search(all, "gar", except = all[3].id).map { it.title })
        val known = mutableMapOf<String, String>()
        val linked = IdeaLinks.insert(field, 6, garden, known)
        assertEquals("Siehe [[Garten]]", linked.text)
        assertEquals(linked.text.length, linked.selection.start)
        assertEquals("Siehe [Garten](idea:${garden.id})", ItemLink.expand(linked.text, known))
        assertEquals("idea:${garden.id}", IdeaLinks.byTitle(all, "garten"))
        assertNull(IdeaLinks.byTitle(all + idea(5, "Garten"), "Garten"))
    }

    @Test
    fun linked_ideas_are_those_linked_to_then_those_linking_here() {
        val me = idea(1, "Ich")
        val garden = idea(2, "Garten")
        val back = idea(3, "Zurück", content = "Siehe [Ich](idea:${me.id})")
        val mention = idea(4, "Nur Text", content = "idea:${me.id}")
        val content = "[Garten](idea:${garden.id}) [Weg](idea:0190a5b2-7c3d-7e4f-8a9b-0c1d2e3f4a59)"
        assertEquals(listOf(garden, back), IdeaLinks.linked(listOf(me, garden, back, mention), me.id, content))
    }
}
