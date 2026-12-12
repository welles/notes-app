using System.Text.Json.Nodes;
using Microsoft.Extensions.DependencyInjection;
using Notes.Core.Ai;
using Notes.Modules.Tasks;

namespace Notes.Server.Tests;

/// <summary>
/// Reminders from the quick entry (step 4): recognised offline on capture, read again by the AI, and in the dialog's title.
/// Now is Friday 2026-11-20, 13:00 in Berlin.
/// </summary>
public sealed class TaskReminderInputTests
{
    /// <summary>Answers by input (the line after "Eingabe: ") with the whole object; remembers the questions.</summary>
    private sealed class FakeAi(Dictionary<string, JsonObject> answers) : IStructuredAi
    {
        public List<string> Asked { get; } = [];
        public bool Enabled => true;
        public bool IsAvailable(AiOptions options) => true;

        public Task<JsonObject?> AskAsync(string instructions, string input, JsonObject schema, AiOptions options, CancellationToken ct = default)
        {
            Asked.Add(input);
            var typed = input.Split('\n').Single(l => l.StartsWith("Eingabe: ", StringComparison.Ordinal))["Eingabe: ".Length..];
            return Task.FromResult(answers.TryGetValue(typed, out var a) ? (JsonObject?)a.DeepClone().AsObject() : null);
        }
    }

    private static JsonObject Answer(string title, string due = "", string time = "", string place = "", string on = "arrive") => new()
    {
        ["title"] = title, ["dueDate"] = due, ["priority"] = "none", ["recurrenceRule"] = "", ["recurrenceFrom"] = "due", ["recurrenceStart"] = "",
        ["reminderTime"] = time, ["reminderPlace"] = place, ["reminderOn"] = on,
    };

    [Fact]
    public async Task Capture_recognises_time_and_place_and_the_ai_corrects_them()
    {
        var ai = new FakeAi(new()
        {
            ["Mülltonne raus um 20 Uhr wenn ich daheim bin"] = Answer("Mülltonne raus", time: "20:00", place: "Zuhause"),
            ["Kino halb 8"] = Answer("Kino", time: "19:30"),
            ["Frühstück halb 8"] = Answer("Frühstück", time: "07:30"),
            ["Bibel Joh 3:16 lesen"] = Answer("Bibel Joh 3:16 lesen"),
            ["Brief um 9 Uhr einwerfen wenn ich im Fitnessstudio bin"] = Answer("Brief einwerfen wenn ich im Fitnessstudio bin", time: "09:00", place: "Fitnessstudio"),
        });
        await using var app = await TasksTests.CreateAsync(ai);
        var home = await app.Places.CreateAsync("Zuhause");

        var a = await app.Tasks.CaptureAsync(TaskContext.DefaultId, "Mülltonne raus um 20 Uhr wenn ich daheim bin");
        var b = await app.Tasks.CaptureAsync(TaskContext.DefaultId, "Kino halb 8");
        var c = await app.Tasks.CaptureAsync(TaskContext.DefaultId, "Brief um 9 Uhr einwerfen wenn ich im Fitnessstudio bin");
        var d = await app.Tasks.CaptureAsync(TaskContext.DefaultId, "Frühstück halb 8");
        var e = await app.Tasks.CaptureAsync(TaskContext.DefaultId, "Bibel Joh 3:16 lesen");

        var first = (await app.Tasks.GetAsync(a))!;
        Assert.Equal(("Mülltonne raus", new DateOnly(2026, 11, 20)), (first.Title, first.DueDate));
        Assert.Equal<TaskReminder>([new DueReminder(new TimeOnly(20, 0)), new PlaceReminder(home, "arrive")], first.Reminders);
        // 9:00 has passed at 13:00: tomorrow.
        Assert.Equal(new DateOnly(2026, 11, 21), (await app.Tasks.GetAsync(c))!.DueDate);
        Assert.Empty((await app.Tasks.GetAsync(b))!.Reminders);

        await app.Services.GetRequiredService<TaskInputReader>().RunAsync();

        Assert.Equal<TaskReminder>([new DueReminder(new TimeOnly(20, 0)), new PlaceReminder(home, "arrive")], (await app.Tasks.GetAsync(a))!.Reminders);
        // "halb 8" the rules do not know: the AI adds it, on the day typed.
        var kino = (await app.Tasks.GetAsync(b))!;
        Assert.Equal<TaskReminder>([new DueReminder(new TimeOnly(19, 30))], kino.Reminders);
        Assert.Equal(new DateOnly(2026, 11, 20), kino.DueDate);
        // A place that does not exist is none; the day recognised offline stays.
        var brief = (await app.Tasks.GetAsync(c))!;
        Assert.Equal<TaskReminder>([new DueReminder(new TimeOnly(9, 0))], brief.Reminders);
        Assert.Equal(new DateOnly(2026, 11, 21), brief.DueDate);
        Assert.Contains("Orte: Zuhause", ai.Asked[0]);
        // A time the rules took wrongly: the AI takes it out, and the day it brought.
        var bible = (await app.Tasks.GetAsync(e))!;
        Assert.Equal(("Bibel Joh 3:16 lesen", (DateOnly?)null), (bible.Title, bible.DueDate));
        Assert.Empty(bible.Reminders);
        // 7:30 had passed when it was typed (13:00): tomorrow, as offline.
        Assert.Equal(new DateOnly(2026, 11, 21), (await app.Tasks.GetAsync(d))!.DueDate);
    }

    [Fact]
    public async Task A_reminder_set_by_the_user_first_ends_the_wait()
    {
        var ai = new FakeAi(new() { ["Bäcker um 18 Uhr"] = Answer("Bäcker", time: "17:00") });
        await using var app = await TasksTests.CreateAsync(ai);
        var id = await app.Tasks.CaptureAsync(TaskContext.DefaultId, "Bäcker um 18 Uhr");
        var task = (await app.Tasks.GetAsync(id))!;

        await app.Tasks.UpdateAsync(task, new TaskEdit("Bäcker", null, null, task.DueDate, Reminders: [new DueReminder(new TimeOnly(18, 30))]));

        Assert.False((await app.Tasks.GetAsync(id))!.InputPending);
        Assert.Equal(0, await app.Services.GetRequiredService<TaskInputReader>().RunAsync());
        Assert.Equal<TaskReminder>([new DueReminder(new TimeOnly(18, 30))], (await app.Tasks.GetAsync(id))!.Reminders);
    }

    [Fact]
    public void A_time_in_the_dialogs_title_is_on_the_tasks_day_and_adds_to_its_reminders()
    {
        var today = new DateOnly(2026, 11, 20);
        var places = new List<PlaceName> { new(Guid.Parse("019a9c00-0000-7000-8000-00000000f002"), "Arbeit") };
        var parsed = TaskEditorTitle.Recognise("Bericht um 9 Uhr abgeben wenn ich bei der Arbeit bin", "Bericht abgeben", today, new DateOnly(2026, 11, 25), new TimeOnly(13, 0), places);

        Assert.NotNull(parsed);
        Assert.Equal(new DateOnly(2026, 11, 25), parsed.DueDate);
        var edit = TaskEditorTitle.Merge(new TaskEdit("x", null, null, new DateOnly(2026, 11, 25), Reminders: [new DueReminder(new TimeOnly(9, 0))]), parsed);
        Assert.Equal("Bericht abgeben", edit.Title);
        Assert.Equal<TaskReminder>([new DueReminder(new TimeOnly(9, 0)), new PlaceReminder(places[0].Id, "arrive")], edit.Reminders!);
        // Words the title had before stay text.
        Assert.Null(TaskEditorTitle.Recognise("Bericht um 9 Uhr abgeben!", "Bericht um 9 Uhr abgeben", today, null, new TimeOnly(13, 0)));
        // A time already past on a task of today: tomorrow, as in the quick entry.
        Assert.Equal(new DateOnly(2026, 11, 21), TaskEditorTitle.Recognise("Anrufen um 9 Uhr", "Anrufen", today, today, new TimeOnly(13, 0))!.DueDate);
        // An overdue task: not on its past day, as in the quick entry instead.
        Assert.Equal(new DateOnly(2026, 11, 20), TaskEditorTitle.Recognise("Anrufen um 18 Uhr", "Anrufen", today, new DateOnly(2026, 11, 19), new TimeOnly(13, 0))!.DueDate);
    }
}
