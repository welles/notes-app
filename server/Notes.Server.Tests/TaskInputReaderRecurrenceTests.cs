using System.Text.Json.Nodes;
using Microsoft.Extensions.DependencyInjection;
using Notes.Core.Ai;
using Notes.Modules.Tasks;

namespace Notes.Server.Tests;

/// <summary>The AI reads recurrences in the quick entry too. Today is Friday 2026-11-20.</summary>
public sealed class TaskInputReaderRecurrenceTests
{
    private sealed class FakeAi(Dictionary<string, JsonObject> answers) : IStructuredAi
    {
        public bool Enabled => true;
        public bool IsAvailable(AiOptions options) => true;

        public Task<JsonObject?> AskAsync(string instructions, string input, JsonObject schema, AiOptions options, CancellationToken ct = default)
        {
            var typed = input.Split('\n').Single(l => l.StartsWith("Eingabe: ", StringComparison.Ordinal))["Eingabe: ".Length..];
            return Task.FromResult(answers.TryGetValue(typed, out var a) ? (JsonObject?)a.DeepClone().AsObject() : null);
        }
    }

    private static JsonObject Answer(string title, string rule, string from = "due", string due = "", string start = "") => new()
    {
        ["title"] = title, ["dueDate"] = due, ["priority"] = "none", ["recurrenceRule"] = rule, ["recurrenceFrom"] = from, ["recurrenceStart"] = start,
    };

    private static async Task<TaskItem> ReadAsync(string input, JsonObject answer)
    {
        await using var app = await TasksTests.CreateAsync(new FakeAi(new() { [input] = answer }));
        var id = await app.Tasks.CaptureAsync(TaskContext.DefaultId, input);
        await app.Services.GetRequiredService<TaskInputReader>().RunAsync();
        return (await app.Tasks.GetAsync(id))!;
    }

    [Fact]
    public async Task The_quick_entry_recognises_a_recurrence_offline()
    {
        await using var app = await TasksTests.CreateAsync();

        var id = await app.Tasks.CaptureAsync(TaskContext.DefaultId, "Müll rausbringen jeden Montag");

        var task = (await app.Tasks.GetAsync(id))!;
        Assert.Equal(("Müll rausbringen", new DateOnly(2026, 11, 23)), (task.Title, task.DueDate));
        Assert.Equal(new TaskRecurrence("FREQ=WEEKLY;BYDAY=MO", "due", new DateOnly(2026, 11, 23), null, "jeden Montag"), task.Recurrence);
    }

    [Fact]
    public async Task The_same_recurrence_from_the_ai_stays_as_it_was()
    {
        var task = await ReadAsync("Müll rausbringn jeden Montag", Answer("Müll rausbringen", "FREQ=WEEKLY;BYDAY=MO", due: "2026-11-23"));

        Assert.Equal(("Müll rausbringen", new DateOnly(2026, 11, 23), false), (task.Title, task.DueDate, task.InputPending));
        Assert.Equal(new TaskRecurrence("FREQ=WEEKLY;BYDAY=MO", "due", new DateOnly(2026, 11, 23), null, "jeden Montag"), task.Recurrence);
    }

    [Fact]
    public async Task The_ai_adds_what_the_rules_do_not_know()
    {
        var task = await ReadAsync("Gießen alle paar Tage", Answer("Gießen", "FREQ=DAILY;INTERVAL=3", from: "done"));

        Assert.Equal(("Gießen", new DateOnly(2026, 11, 20)), (task.Title, task.DueDate));
        Assert.Equal(new TaskRecurrence("FREQ=DAILY;INTERVAL=3", "done", new DateOnly(2026, 11, 20)), task.Recurrence);
    }

    [Fact]
    public async Task The_ai_anchors_a_fixed_rule_on_its_first_day_and_takes_count_as_times_left()
    {
        var task = await ReadAsync("Physio 6 Termine immer dienstags", Answer("Physio", "FREQ=WEEKLY;BYDAY=TU;COUNT=6", from: "done"));

        Assert.Equal(new DateOnly(2026, 11, 24), task.DueDate);
        Assert.Equal(new TaskRecurrence("FREQ=WEEKLY;BYDAY=TU", "due", new DateOnly(2026, 11, 24), 6, "immer dienstags"), task.Recurrence);
    }

    [Fact]
    public async Task The_ai_takes_away_a_recurrence_the_rules_got_wrong()
    {
        var task = await ReadAsync("Buch Jeden Tag ein Gedicht kaufen", Answer("Buch „Jeden Tag ein Gedicht“ kaufen", ""));

        Assert.Equal(("Buch „Jeden Tag ein Gedicht“ kaufen", (DateOnly?)null, (string?)null), (task.Title, task.DueDate, task.RecurrenceJson));
    }

    [Fact]
    public async Task The_ai_leaving_out_the_end_the_rules_found_keeps_it()
    {
        var task = await ReadAsync("Training dienstags für 3 Wochen", Answer("Training", "FREQ=WEEKLY;BYDAY=TU"));

        Assert.Equal(("FREQ=WEEKLY;BYDAY=TU;UNTIL=20261210", "dienstags für 3 Wochen"), (task.Recurrence!.Rule, task.Recurrence.Input));

        // A count is the AI's to judge ("3 mal" can be three times a day).
        var counted = await ReadAsync("Tabletten jeden Tag 3 mal nehmen", Answer("Tabletten nehmen", "FREQ=DAILY", from: "done"));
        Assert.Null(counted.Recurrence!.Remaining);
    }

    [Fact]
    public async Task A_rule_this_version_does_not_understand_keeps_the_offline_one()
    {
        var task = await ReadAsync("Tabletten jeden Tag", Answer("Tabletten", "FREQ=HOURLY;INTERVAL=8", due: "2026-11-25"));

        Assert.Equal(new DateOnly(2026, 11, 20), task.DueDate);
        Assert.Equal("FREQ=DAILY", task.Recurrence!.Rule);
    }

    [Fact]
    public async Task An_older_app_ticking_off_its_copy_from_before_the_ai_keeps_what_the_ai_read()
    {
        const string typed = "Müll rausbringn jeden Montag";
        await using var app = await TasksTests.CreateAsync(new FakeAi(new() { [typed] = Answer("Müll rausbringen", "FREQ=WEEKLY;BYDAY=MO", due: "2026-11-23") }));
        var id = Guid.CreateVersion7();
        // An older app read only the day.
        await app.PushOneAsync(TasksTests.NewTask(id, "Müll rausbringn jeden", extra: new() { ["dueDate"] = "2026-11-23", ["input"] = typed, ["inputPending"] = true }));
        var old = (await app.PullAllAsync()).Last(e => e.Id == id).Data!;
        await app.Services.GetRequiredService<TaskInputReader>().RunAsync();
        old["completedAt"] = "2026-11-20T13:00:00.000Z";

        await app.PushOneAsync(TestApp.Edit(TaskItem.TypeName, id, old["version"]!.GetValue<long>(), app.Time.UtcNow.AddHours(1), old));

        var task = (await app.Tasks.GetAsync(id))!;
        Assert.Equal(("Müll rausbringen", null, new DateOnly(2026, 11, 30)), (task.Title, task.CompletedAt, task.DueDate));
        Assert.Equal("FREQ=WEEKLY;BYDAY=MO", task.Recurrence!.Rule);
    }

    [Fact]
    public async Task The_same_recurrence_in_another_key_order_does_not_end_the_wait()
    {
        await using var app = await TasksTests.CreateAsync(new FakeAi([]));
        var id = await app.Tasks.CaptureAsync(TaskContext.DefaultId, "Gießen jeden Montag");
        var data = (await app.PullAllAsync()).Last(e => e.Id == id).Data!;
        var r = data["recurrence"]!.AsObject();
        data["recurrence"] = new JsonObject { ["input"] = r["input"]!.DeepClone(), ["start"] = r["start"]!.DeepClone(), ["from"] = r["from"]!.DeepClone(), ["rule"] = r["rule"]!.DeepClone() };
        data["description"] = "Gießkanne im Keller";
        app.Time.Advance(TimeSpan.FromMinutes(1));

        await app.PushOneAsync(TestApp.Edit(TaskItem.TypeName, id, data["version"]!.GetValue<long>(), app.Time.UtcNow, data));

        Assert.True((await app.Tasks.GetAsync(id))!.InputPending);
    }

    [Fact]
    public async Task A_count_the_sync_would_refuse_keeps_the_offline_recurrence()
    {
        var task = await ReadAsync("Vokabeln jeden Tag", Answer("Vokabeln", "FREQ=DAILY;COUNT=10000"));

        Assert.Equal(("FREQ=DAILY", null, false), (task.Recurrence!.Rule, task.Recurrence.Remaining, task.InputPending));
    }

    [Fact]
    public async Task Changing_the_recurrence_first_ends_the_wait()
    {
        await using var app = await TasksTests.CreateAsync(new FakeAi([]));
        var id = await app.Tasks.CaptureAsync(TaskContext.DefaultId, "Gießen jeden Montag");

        await app.Tasks.SetRecurrenceAsync(id, null);

        Assert.False((await app.Tasks.GetAsync(id))!.InputPending);
    }
}
