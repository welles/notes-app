package dev.welles.notes.core.model

import kotlin.test.Test
import kotlin.test.assertEquals

/** Links in an editor as `[[Titel]]`, stored with their id (same cases as the server's `ItemLinkEditorTests`). */
class ItemLinkEditorTest {
    private val a = "idea:01a276f3-9db3-741a-8f90-0faeb6674db1"
    private val b = "task:01a276f3-8305-70f8-a1f5-1ec443733533"

    @Test
    fun links_show_without_their_id_and_come_back_as_they_were() {
        val image = "![Bild](image:${"a".repeat(64)}.webp)"
        val stored = "Im [Workshop]($a) bauen\n- [Holz kaufen]($b)\n$image [Web](https://example.org)"
        val known = mutableMapOf<String, String>()
        val shown = ItemLink.shorten(stored, known)
        assertEquals("Im [[Workshop]] bauen\n- [[Holz kaufen]]\n$image [Web](https://example.org)", shown)
        assertEquals(stored, ItemLink.expand(shown, known))
        assertEquals(stored.replace(" bauen", " zusammen bauen"), ItemLink.expand(shown.replace(" bauen", " zusammen bauen"), known))
    }

    @Test
    fun a_link_stays_whole_where_its_short_form_would_not_come_back() {
        val known = mutableMapOf<String, String>()
        val stored = "[Plan]($a) und [Plan]($b), [Notiz]($a) neben [[Notiz]]"
        val shown = ItemLink.shorten(stored, known)
        assertEquals("[[Plan]] und [Plan]($b), [Notiz]($a) neben [[Notiz]]", shown)
        assertEquals(stored, ItemLink.expand(shown, known))
    }

    @Test
    fun an_unknown_title_stays_as_typed_and_a_picked_one_is_known() {
        val known = mutableMapOf<String, String>()
        assertEquals("[[Neu]]", ItemLink.expand("[[Neu]]", known))
        assertEquals("[[Workshop]]", ItemLink.parse(a)!!.toEditor("Work[shop]", known))
        assertEquals("Siehe [Workshop]($a)", ItemLink.expand("Siehe [[Workshop]]", known))
        assertEquals("[Workshop]($b)", ItemLink.parse(b)!!.toEditor("Workshop", known))
    }
}
