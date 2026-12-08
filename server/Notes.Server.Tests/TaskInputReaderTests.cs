using System.Text.Json.Nodes;
using Microsoft.Extensions.DependencyInjection;
using Notes.Core.Ai;
using Notes.Core.Sync;
using Notes.Modules.Tasks;

namespace Notes.Server.Tests;

public sealed class TaskInputReaderTests
{
    /// <summary>Answers by input (the line after "Eingabe: "); counts the questions.</summary>
    private sealed class FakeAi(Dictionary<string, (string Title, string DueDate, string Priority)> answers) : IStructuredAi
    {
        public List<string> Asked { get; } = [];
        public bool Enabled => true;
        public bool IsAvailable(AiOptions options) => true;

        public Task<JsonObject?> AskAsync(string instructions, string input, JsonObject schema, AiOptions options, CancellationToken ct = default)
        {
            Asked.Add(input);
            var typed = input.Split('\n').Single(l => l.StartsWith("Eingabe: ", StringComparison.Ordinal))["Eingabe: ".Length..];
            return Task.FromResult(answers.TryGetValue(typed, out var a)
                ? new JsonObject { ["title"] = a.Title, ["dueDate"] = a.DueDate, ["priority"] = a.Priority }
                : null);
        }
    }

    private static TaskInputReader Reader(TestApp app) => app.Services.GetRequiredService<TaskInputReader>();

    [Fact]
    public async Task The_quick_entry_takes_out_day_and_priority_and_the_ai_fixes_the_rest()
    {
        var ai = new FakeAi(new() { ["P1 Heute Email an Chef schreibn"] = ("Email an Chef schreiben", "2026-11-20", "1") });
        await using var app = await TasksTests.CreateAsync(ai);

        var id = await app.Tasks.CaptureAsync(TaskContext.DefaultId, "P1 Heute Email an Chef schreibn");

        var task = (await app.Tasks.GetAsync(id))!;
        Assert.Equal(("Email an Chef schreibn", 1, new DateOnly(2026, 11, 20)), (task.Title, task.Priority, task.DueDate));
        Assert.Equal(("P1 Heute Email an Chef schreibn", true), (task.Input, task.InputPending));

        Assert.Equal(1, await Reader(app).RunAsync());

        task = (await app.Tasks.GetAsync(id))!;
        Assert.Equal(("Email an Chef schreiben", 1, new DateOnly(2026, 11, 20), false), (task.Title, task.Priority, task.DueDate, task.InputPending));
        Assert.Equal("P1 Heute Email an Chef schreibn", task.Input);
        Assert.Contains("Eingabetag: Freitag, 2026-11-20", ai.Asked.Single());
        Assert.Equal(0, await Reader(app).RunAsync());
    }

    [Fact]
    public async Task The_ai_has_the_last_word_on_the_day()
    {
        var ai = new FakeAi(new() { ["Guten Morgen sagen"] = ("Guten Morgen sagen", "", "none") });
        await using var app = await TasksTests.CreateAsync(ai);
        var id = await app.Tasks.CaptureAsync(TaskContext.DefaultId, "Guten Morgen sagen");
        Assert.Equal(("Guten sagen", new DateOnly(2026, 11, 21)), ((await app.Tasks.GetAsync(id))!.Title, (await app.Tasks.GetAsync(id))!.DueDate));

        await Reader(app).RunAsync();

        var task = (await app.Tasks.GetAsync(id))!;
        Assert.Equal(("Guten Morgen sagen", (DateOnly?)null), (task.Title, task.DueDate));
    }

    [Fact]
    public async Task A_change_by_the_user_first_ends_the_wait()
    {
        var ai = new FakeAi(new() { ["morgen Stuer machen"] = ("Steuer machen", "2026-11-21", "none") });
        await using var app = await TasksTests.CreateAsync(ai);
        var id = await app.Tasks.CaptureAsync(TaskContext.DefaultId, "morgen Stuer machen");

        await app.Tasks.UpdateAsync((await app.Tasks.GetAsync(id))!, new TaskEdit("Stuer erledigen", null, null, new DateOnly(2026, 11, 21)));

        Assert.False((await app.Tasks.GetAsync(id))!.InputPending);
        Assert.Equal(0, await Reader(app).RunAsync());
        Assert.Empty(ai.Asked);
        Assert.Equal("Stuer erledigen", (await app.Tasks.GetAsync(id))!.Title);
    }

    [Fact]
    public async Task Without_ai_the_input_just_stops_waiting()
    {
        await using var app = await TasksTests.CreateAsync(NoAi.Instance);
        var id = await app.Tasks.CaptureAsync(TaskContext.DefaultId, "p2 Auto waschen");

        Assert.Equal(1, await Reader(app).RunAsync());

        var task = (await app.Tasks.GetAsync(id))!;
        Assert.Equal(("Auto waschen", 2, false), (task.Title, task.Priority, task.InputPending));
    }

    [Fact]
    public async Task An_app_copy_from_before_the_ai_keeps_what_the_ai_made()
    {
        var ai = new FakeAi(new() { ["Zahnarzt anrufne morgen"] = ("Zahnarzt anrufen", "2026-11-21", "none") });
        await using var app = await TasksTests.CreateAsync(ai);
        var id = Guid.CreateVersion7();
        var created = await app.PushOneAsync(TasksTests.NewTask(id, "Zahnarzt anrufne", extra: new()
        {
            ["dueDate"] = "2026-11-21", ["input"] = "Zahnarzt anrufne morgen", ["inputPending"] = true,
        }));
        await Reader(app).RunAsync();

        // The app ticks it off on its copy from before (whole task, still pending, old title).
        var stale = TasksTests.NewTask(id, "Zahnarzt anrufne", extra: new()
        {
            ["dueDate"] = "2026-11-21", ["input"] = "Zahnarzt anrufne morgen", ["inputPending"] = true,
            ["completedAt"] = "2026-11-20T11:00:00.000Z",
        }) with { BaseVersion = created.Server!.Version, ModifiedAt = new DateTime(2026, 11, 20, 11, 0, 0, DateTimeKind.Utc) };
        Assert.Equal(PushStatus.Conflict, (await app.PushOneAsync(stale)).Status); // last write wins, on the stored task

        var task = (await app.Tasks.GetAsync(id))!;
        Assert.Equal(("Zahnarzt anrufen", false), (task.Title, task.InputPending));
        Assert.NotNull(task.CompletedAt);
    }

    [Fact]
    public async Task An_input_too_long_is_refused()
    {
        await using var app = await TasksTests.CreateAsync();
        var result = await app.PushOneAsync(TasksTests.NewTask(Guid.CreateVersion7(), "A", extra: new() { ["input"] = new string('x', 1001) }));
        Assert.Equal(PushStatus.Rejected, result.Status);
    }

    [Fact]
    public async Task A_day_given_by_the_heute_view_stays_when_the_input_has_none()
    {
        var ai = new FakeAi(new() { ["Milch kaufen"] = ("Milch kaufen", "", "none") });
        await using var app = await TasksTests.CreateAsync(ai);
        var id = await app.Tasks.CaptureAsync(TaskContext.DefaultId, "Milch kaufen", new DateOnly(2026, 11, 20));

        await Reader(app).RunAsync();

        var task = (await app.Tasks.GetAsync(id))!;
        Assert.Equal((new DateOnly(2026, 11, 20), false), (task.DueDate, task.InputPending));
    }

    [Fact]
    public async Task Without_an_answer_the_input_stops_waiting_after_a_few_tries()
    {
        var ai = new FakeAi([]);
        await using var app = await TasksTests.CreateAsync(ai);
        var id = await app.Tasks.CaptureAsync(TaskContext.DefaultId, "Rätselhaft");

        for (var i = 1; i <= TaskInputReader.MaxAttempts; i++)
        {
            Assert.Equal(0, await Reader(app).RunAsync());
            Assert.Equal(i, ai.Asked.Count);
            if (i == TaskInputReader.MaxAttempts) break;
            // Not again before its time.
            app.Time.Now += TaskInputReader.RetryAfter(i) - TimeSpan.FromMinutes(1);
            Assert.Equal(0, await Reader(app).RunAsync());
            Assert.Equal(i, ai.Asked.Count);
            app.Time.Now += TimeSpan.FromMinutes(1);
        }
        Assert.True((await app.Tasks.GetAsync(id))!.InputPending);

        Assert.Equal(1, await Reader(app).RunAsync());
        Assert.False((await app.Tasks.GetAsync(id))!.InputPending);
        Assert.Equal(TaskInputReader.MaxAttempts, ai.Asked.Count);
    }

    [Fact]
    public async Task A_rename_from_an_app_of_an_earlier_version_ends_the_wait()
    {
        var ai = new FakeAi(new() { ["morgen Stuer"] = ("Steuer", "2026-11-21", "none") });
        await using var app = await TasksTests.CreateAsync(ai);
        var id = await app.Tasks.CaptureAsync(TaskContext.DefaultId, "morgen Stuer");
        var task = (await app.Tasks.GetAsync(id))!;

        // The earlier app keeps inputPending as it got it and sends the whole task, renamed.
        await app.PushOneAsync(TestApp.Edit(TaskItem.TypeName, id, task.Version, task.ModifiedAt.AddMinutes(1), new()
        {
            ["title"] = "Steuererklärung", ["input"] = "morgen Stuer", ["inputPending"] = true, ["dueDate"] = "2026-11-21",
        }));

        Assert.False((await app.Tasks.GetAsync(id))!.InputPending);
        Assert.Equal(0, await Reader(app).RunAsync());
        Assert.Equal("Steuererklärung", (await app.Tasks.GetAsync(id))!.Title);
    }
}
