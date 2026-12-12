namespace Notes.Modules.Tasks;

/// <summary>
/// A title written in the task dialog, read like the quick entry (<see cref="TaskInput"/>): what it says wins over the
/// chips. Same rules as the apps' <c>EditorTitle</c>.
/// </summary>
public static class TaskEditorTitle
{
    /// <summary>
    /// What saving takes out of <paramref name="title"/>; null if it says nothing new. <paramref name="previous"/>: the
    /// title before the edit (null for a new task). A recurrence without a day of its own in the title begins on the task's
    /// day <paramref name="due"/> if that is after today, as when picked in the dialog.
    /// </summary>
    public static TaskInput.Parsed? Recognise(string title, string? previous, DateOnly today, DateOnly? due)
    {
        if (TaskInput.Parse(title, today, previous) is not { Spans.Count: > 0 } parsed) return null;
        if (parsed.Recurrence is null || parsed.Spans.Any(s => s.Kind == TaskInput.Kind.Date) || due is not { } d || d <= today) return parsed;
        var span = parsed.Spans.First(s => s.Kind == TaskInput.Kind.Recurrence);
        return RecurrenceInput.Find(title[span.Start..span.End], today)?.StartingOn(d) is { } anchored
            ? parsed with { Recurrence = anchored, DueDate = anchored.Start }
            : parsed;
    }

    /// <summary>The dialog's values with what the title says (<see cref="Recognise"/>) in place of the chips.</summary>
    public static TaskEdit Merge(TaskEdit edit, TaskInput.Parsed? parsed) => parsed is null ? edit : edit with
    {
        Title = parsed.Title,
        Priority = parsed.Priority ?? edit.Priority,
        DueDate = parsed.DueDate ?? edit.DueDate,
        Recurrence = parsed.Recurrence ?? edit.Recurrence,
        RecurrenceEdited = edit.RecurrenceEdited || parsed.Recurrence is not null,
    };
}
