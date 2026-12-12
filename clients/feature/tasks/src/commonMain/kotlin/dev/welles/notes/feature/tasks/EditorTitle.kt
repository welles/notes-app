package dev.welles.notes.feature.tasks

import dev.welles.notes.feature.tasks.data.TaskEdit
import kotlinx.datetime.LocalDate

/**
 * A title written in the task editor, read like the quick entry ([TaskInput]): what it says wins over the chips. Same
 * rules as the server's `TaskEditorTitle`.
 */
object EditorTitle {
    /**
     * What saving takes out of [title]; null if it says nothing new. [previous]: the title before the edit (null for a new
     * task). A recurrence without a day of its own in the title begins on the task's day [due] if that is after today, as
     * when picked in the editor.
     */
    fun recognise(title: String, previous: String?, today: LocalDate, due: LocalDate?): TaskInput.Parsed? {
        val parsed = TaskInput.parse(title, today, previous).takeIf { it.spans.isNotEmpty() } ?: return null
        if (parsed.recurrence == null || parsed.spans.any { it.kind == TaskInput.Kind.Date } || due == null || due <= today) return parsed
        val span = parsed.spans.first { it.kind == TaskInput.Kind.Recurrence }
        val anchored = RecurrenceInput.find(title.substring(span.start, span.end), today)?.startingOn(due) ?: return parsed
        return parsed.copy(recurrence = anchored, dueDate = anchored.start)
    }

    /** The editor's values with what the title says ([recognise]) in place of the chips. */
    fun merge(edit: TaskEdit, parsed: TaskInput.Parsed?): TaskEdit = if (parsed == null) edit else edit.copy(
        title = parsed.title,
        priority = parsed.priority ?: edit.priority,
        priorityChanged = edit.priorityChanged || parsed.priority != null,
        dueDate = parsed.dueDate ?: edit.dueDate,
        dueDateChanged = edit.dueDateChanged || parsed.dueDate != null,
        recurrence = parsed.recurrence ?: edit.recurrence,
        recurrenceChanged = edit.recurrenceChanged || parsed.recurrence != null,
    )
}
