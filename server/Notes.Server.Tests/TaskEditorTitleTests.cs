using Notes.Modules.Tasks;

namespace Notes.Server.Tests;

public sealed class TaskEditorTitleTests
{
    private static readonly DateOnly Today = new(2026, 12, 8); // a Tuesday

    [Fact]
    public void Title_words_win_over_the_chips()
    {
        var edit = new TaskEdit("Steuer morgen P2", "x", 1, new DateOnly(2026, 12, 20));
        var merged = TaskEditorTitle.Merge(edit, TaskEditorTitle.Recognise(edit.Title, "Steuer", Today, edit.DueDate));
        Assert.Equal(new TaskEdit("Steuer", "x", 2, new DateOnly(2026, 12, 9)), merged);
    }

    [Fact]
    public void Nothing_new_leaves_the_dialog_as_it_is()
    {
        Assert.Null(TaskEditorTitle.Recognise("Guten Morgen sagen!", "Guten Morgen sagen", Today, null));
        var edit = new TaskEdit("Steuer", null, 3, null);
        Assert.Same(edit, TaskEditorTitle.Merge(edit, null));
    }

    [Fact]
    public void A_recurrence_begins_on_the_tasks_later_day_as_in_the_dialog()
    {
        var parsed = TaskEditorTitle.Recognise("Bericht jeden Montag", "Bericht", Today, new DateOnly(2026, 12, 20))!;
        Assert.Equal(new DateOnly(2026, 12, 21), parsed.DueDate);
        Assert.Equal(new DateOnly(2026, 12, 21), parsed.Recurrence!.Start);
        var merged = TaskEditorTitle.Merge(new TaskEdit("Bericht jeden Montag", null, null, new DateOnly(2026, 12, 20)), parsed);
        Assert.True(merged.RecurrenceEdited);
        Assert.Equal("Bericht", merged.Title);
        // A day of its own in the title wins.
        Assert.Equal(new DateOnly(2026, 12, 9), TaskEditorTitle.Recognise("Bericht morgen jeden Tag", "Bericht", Today, new DateOnly(2026, 12, 20))!.DueDate);
        // Without a later day: from today.
        Assert.Equal(new DateOnly(2026, 12, 14), TaskEditorTitle.Recognise("Bericht jeden Montag", "Bericht", Today, Today)!.DueDate);
    }
}
