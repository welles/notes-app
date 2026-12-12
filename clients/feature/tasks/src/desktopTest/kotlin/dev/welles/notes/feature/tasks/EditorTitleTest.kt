package dev.welles.notes.feature.tasks

import dev.welles.notes.feature.tasks.data.TaskEdit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate

class EditorTitleTest {
    private val today = LocalDate(2026, 12, 8) // a Tuesday

    @Test
    fun title_words_win_over_the_chips_and_count_as_changed() {
        val edit = TaskEdit("Steuer morgen P2", "x", 1, LocalDate(2026, 12, 20), dueDateChanged = false, titleChanged = true, priorityChanged = false)
        val merged = EditorTitle.merge(edit, EditorTitle.recognise(edit.title, "Steuer", today, edit.dueDate))
        assertEquals(TaskEdit("Steuer", "x", 2, LocalDate(2026, 12, 9), dueDateChanged = true, titleChanged = true, priorityChanged = true), merged)
    }

    @Test
    fun nothing_new_leaves_the_editor_as_it_is() {
        assertNull(EditorTitle.recognise("Guten Morgen sagen!", "Guten Morgen sagen", today, null))
        val edit = TaskEdit("Steuer", null, 3, null)
        assertSame(edit, EditorTitle.merge(edit, null))
    }

    @Test
    fun a_recurrence_begins_on_the_tasks_later_day_as_in_the_editor() {
        val parsed = EditorTitle.recognise("Bericht jeden Montag", "Bericht", today, LocalDate(2026, 12, 20))!!
        assertEquals(LocalDate(2026, 12, 21), parsed.dueDate)
        assertEquals(LocalDate(2026, 12, 21), parsed.recurrence!!.start)
        val merged = EditorTitle.merge(TaskEdit("Bericht jeden Montag", null, null, LocalDate(2026, 12, 20), dueDateChanged = false), parsed)
        assertTrue(merged.recurrenceChanged && merged.dueDateChanged)
        assertEquals("Bericht", merged.title)
        // A day of its own in the title wins.
        assertEquals(LocalDate(2026, 12, 9), EditorTitle.recognise("Bericht morgen jeden Tag", "Bericht", today, LocalDate(2026, 12, 20))!!.dueDate)
        // Without a later day: from today.
        assertEquals(LocalDate(2026, 12, 14), EditorTitle.recognise("Bericht jeden Montag", "Bericht", today, today)!!.dueDate)
    }
}
