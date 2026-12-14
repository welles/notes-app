package dev.welles.notes.feature.ideas

import dev.welles.notes.feature.ideas.data.IdeaHistory
import dev.welles.notes.feature.ideas.data.IdeaText
import dev.welles.notes.feature.ideas.data.LineDiff
import dev.welles.notes.feature.ideas.data.LineDiff.Kind.Added
import dev.welles.notes.feature.ideas.data.LineDiff.Kind.Removed
import dev.welles.notes.feature.ideas.data.LineDiff.Kind.Same
import dev.welles.notes.feature.ideas.data.RevisionTimes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

class IdeaTextTest {
    @Test
    fun line_diff_marks_removed_and_added_lines() {
        val lines = LineDiff.compare("a\nb\nc", "a\nB\nc\nd")
        assertEquals(
            listOf(LineDiff.Line(Same, "a"), LineDiff.Line(Removed, "b"), LineDiff.Line(Added, "B"), LineDiff.Line(Same, "c"), LineDiff.Line(Added, "d")),
            lines,
        )
        assertEquals(listOf(LineDiff.Line(Added, "neu")), LineDiff.compare("", "neu"))
        assertTrue(LineDiff.compare("x\ny", "x\ny").all { it.kind == Same })
    }

    @Test
    fun previews_skip_the_first_line_of_untitled_ideas() {
        assertEquals(listOf("zweite"), IdeaText.lines(null, "Erste\n- zweite"))
        assertEquals(listOf("Erste", "zweite"), IdeaText.lines("Titel", "Erste\n\nzweite"))
        assertEquals(listOf("zweite"), IdeaText.lines("Werkstatt für Kinder", "# Werkstatt für Kinder:\nzweite"))
        assertFalse(IdeaText.isLong(null, "Kurz"))
        assertTrue(IdeaText.isLong("T", "a\nb"))
    }

    @Test
    fun revisions_are_read_from_the_server_json() {
        val json = Json.parseToJsonElement(
            """{"id":"r1","seq":3,"createdAt":"2026-12-14T09:00:00Z","updatedAt":"2026-12-14T09:05:00Z","author":"claude","lost":false,"title":null,"content":"Text"}""",
        ).jsonObject
        val r = IdeaHistory.revision(json)!!
        assertEquals(3, r.seq)
        assertEquals("Claude", r.authorLabel)
        assertNull(r.title)
        val lost = r.copy(id = "r2", lost = true)
        val older = r.copy(id = "r0", seq = 1)
        assertEquals(r, IdeaHistory.current(listOf(lost, r, older)))
        // A lost change compares to the text it lost against; a version to the one before it.
        assertEquals(r, IdeaHistory.before(listOf(lost, r, older), 0))
        assertEquals(older, IdeaHistory.before(listOf(lost, r, older), 1))
        assertNull(IdeaHistory.before(listOf(lost, r, older), 2))
    }

    @Test
    fun revision_times_read_like_a_clock() {
        val times = RevisionTimes(TestClock(Instant.parse("2026-12-14T15:00:00Z"))) { TimeZone.UTC }
        assertEquals("14:39", times.label("2026-12-14T14:39:10Z"))
        assertEquals("Gestern 08:05", times.label("2026-12-13T08:05:00Z"))
        assertEquals("03.12. 14:39", times.label("2026-12-03T14:39:00Z"))
        assertEquals("03.12.2025 14:39", times.label("2025-12-03T14:39:00Z"))
        assertEquals("", times.label("kaputt"))
    }
}
