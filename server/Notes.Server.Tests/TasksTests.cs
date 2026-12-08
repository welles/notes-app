using System.Text.Json.Nodes;
using Microsoft.EntityFrameworkCore;
using Notes.Core;
using Notes.Core.Ai;
using Notes.Core.Contexts;
using Notes.Core.Sync;
using Notes.Modules.Shopping;
using Notes.Modules.Tasks;

namespace Notes.Server.Tests;

public sealed class TasksTests
{
    private static readonly DateTime T0 = new(2026, 11, 20, 10, 0, 0, DateTimeKind.Utc);

    /// <summary>An icon in today's style, as the painter stores it.</summary>
    internal static readonly string Current = IconSvg.Mark(ShoppingIconSvgTests.Small);

    internal static async Task<TestApp> CreateAsync(IStructuredAi? ai = null, Dictionary<string, string?>? settings = null)
    {
        var app = await TestApp.CreateProductionAsync(ai, settings);
        await app.AllContexts.PrepareAsync(assignColors: false);
        return app;
    }

    internal static PushEnvelope NewTask(Guid id, string title, Guid? contextId = null, JsonObject? extra = null)
    {
        var data = new JsonObject
        {
            ["contextId"] = (contextId ?? TaskContext.DefaultId).ToString(),
            ["title"] = title,
            ["description"] = null,
            ["priority"] = null,
            ["position"] = 0,
            ["completedAt"] = null,
            ["icon"] = null,
        };
        foreach (var (key, value) in extra ?? []) data[key] = value?.DeepClone();
        return new PushEnvelope(TaskItem.TypeName, id, null, T0, false, data);
    }

    private static async Task<JsonObject> PulledAsync(TestApp app, Guid id) =>
        (await app.PullAllAsync()).Last(e => e.Id == id).Data!;

    [Fact]
    public async Task The_default_tasks_context_is_seeded_and_published()
    {
        await using var app = await CreateAsync();
        var contexts = app.AllContexts.For(TaskContext.TypeName);

        Assert.Contains(TaskContext.TypeName, app.AllContexts.Types);
        var privat = Assert.Single(await contexts.ListAsync());
        Assert.Equal((TaskContext.DefaultId, "Privat"), (privat.Id, privat.Name));
        Assert.True(privat.Version > 0);
        Assert.Contains(await app.PullAllAsync(), e => e.EntityType == TaskContext.TypeName && e.Id == TaskContext.DefaultId);
        Assert.Equal(TaskContext.TypeName, app.Handlers.Get(TaskItem.TypeName).ContextType);
        Assert.False(await contexts.TryDeleteAsync(TaskContext.DefaultId));
    }

    [Fact]
    public async Task A_task_round_trips_with_a_trimmed_title()
    {
        await using var app = await CreateAsync();
        var id = Guid.CreateVersion7();

        var result = await app.PushOneAsync(NewTask(id, "  Zahnarzt anrufen ", extra: new()
        {
            ["description"] = "**Kontrolle**", ["priority"] = 2, ["position"] = 1.5, ["completedAt"] = "2026-11-20T10:00:00.000Z",
        }));

        Assert.Equal(PushStatus.Accepted, result.Status);
        var data = await PulledAsync(app, id);
        Assert.Equal("Zahnarzt anrufen", data["title"]!.GetValue<string>());
        Assert.Equal("**Kontrolle**", data["description"]!.GetValue<string>());
        Assert.Equal(2, data["priority"]!.GetValue<int>());
        Assert.Equal(1.5, data["position"]!.GetValue<double>());
        Assert.Equal("2026-11-20T10:00:00.000Z", data["completedAt"]!.GetValue<string>());
        Assert.Null(data["icon"]);
        Assert.Equal(TaskContext.DefaultId.ToString(), data["contextId"]!.GetValue<string>());
    }

    public static TheoryData<string, JsonNode?> InvalidFields => new()
    {
        { "title", "" },
        { "title", "   " },
        { "title", null },
        { "title", new string('x', TaskItem.MaxTitleLength + 1) },
        { "priority", 0 },
        { "priority", -1 },
        { "priority", 1.5 },
        { "priority", "1" },
        { "position", "1" },
        { "completedAt", "gestern" },
        { "icon", "<svg><script>alert(1)</script></svg>" },
    };

    [Theory]
    [MemberData(nameof(InvalidFields))]
    public async Task Invalid_fields_are_rejected(string field, JsonNode? value)
    {
        await using var app = await CreateAsync();

        var result = await app.PushOneAsync(NewTask(Guid.CreateVersion7(), "Aufgabe", extra: new() { [field] = value?.DeepClone() }));

        Assert.Equal(PushStatus.Rejected, result.Status);
        Assert.StartsWith(RejectReasons.InvalidData, result.Reason);
    }

    [Fact]
    public async Task A_new_task_needs_a_title()
    {
        await using var app = await CreateAsync();

        var result = await app.PushOneAsync(new PushEnvelope(TaskItem.TypeName, Guid.CreateVersion7(), null, T0, false,
            new JsonObject { ["contextId"] = TaskContext.DefaultId.ToString(), ["priority"] = 1 }));

        Assert.Equal((PushStatus.Rejected, "invalid_data: 'title' is required."), (result.Status, result.Reason));
    }

    [Fact]
    public async Task An_unknown_priority_is_kept_and_shown_as_none()
    {
        await using var app = await CreateAsync();
        var id = Guid.CreateVersion7();

        Assert.Equal(PushStatus.Accepted, (await app.PushOneAsync(NewTask(id, "Steuern", extra: new() { ["priority"] = 4 }))).Status);

        Assert.Equal(4, (await PulledAsync(app, id))["priority"]!.GetValue<int>());
        var task = (await app.Tasks.GetAsync(id))!;
        Assert.Null(TaskPriorities.Known(task.Priority));
        Assert.Equal("tasks-p0", TaskPriorities.CssClass(task.Priority));

        // Saving the dialog unchanged keeps it; picking one replaces it.
        await app.Tasks.UpdateAsync(task, new TaskEdit("Steuern", null, null, null));
        Assert.Equal(4, (await app.Tasks.GetAsync(id))!.Priority);
        await app.Tasks.UpdateAsync(task, new TaskEdit("Steuern", null, 1, null));
        Assert.Equal(1, (await app.Tasks.GetAsync(id))!.Priority);
    }

    [Fact]
    public async Task Tasks_must_be_in_a_tasks_context()
    {
        await using var app = await CreateAsync();

        var inCore = await app.PushOneAsync(NewTask(Guid.CreateVersion7(), "x", Context.DefaultId));
        var unknown = await app.PushOneAsync(NewTask(Guid.CreateVersion7(), "x", Guid.CreateVersion7()));
        var stickyInTasks = await app.PushOneAsync(TestApp.NewSticky(Guid.CreateVersion7(), T0, "x", contextId: TaskContext.DefaultId));

        Assert.Equal((PushStatus.Rejected, RejectReasons.UnknownContext), (inCore.Status, inCore.Reason));
        Assert.Equal((PushStatus.Rejected, RejectReasons.UnknownContext), (unknown.Status, unknown.Reason));
        Assert.Equal((PushStatus.Rejected, RejectReasons.UnknownContext), (stickyInTasks.Status, stickyInTasks.Reason));
    }

    [Fact]
    public async Task Unknown_fields_survive_an_edit_from_the_web()
    {
        await using var app = await CreateAsync();
        var id = Guid.CreateVersion7();
        await app.PushOneAsync(NewTask(id, "Steuern", extra: new() { ["labels"] = new JsonArray("finanzen") }));

        await app.Tasks.UpdateAsync((await app.Tasks.GetAsync(id))!, new TaskEdit("Steuern", "Belege", 2, null));

        var data = await PulledAsync(app, id);
        Assert.Equal("finanzen", data["labels"]![0]!.GetValue<string>());
        Assert.Equal("Belege", data["description"]!.GetValue<string>());
    }

    [Fact]
    public async Task New_tasks_go_to_the_end_and_completing_moves_them_to_the_done_list()
    {
        await using var app = await CreateAsync();
        var a = await app.Tasks.CreateAsync(TaskContext.DefaultId, " A ");
        var b = await app.Tasks.CreateAsync(TaskContext.DefaultId, "B", priority: 1);
        app.Time.Advance(TimeSpan.FromMinutes(1));
        var c = await app.Tasks.CreateAsync(TaskContext.DefaultId, "C");

        Assert.Equal([a, b, c], (await app.Tasks.ListOpenAsync(TaskContext.DefaultId)).Select(t => t.Id));
        Assert.Equal("A", (await app.Tasks.GetAsync(a))!.Title);

        await app.Tasks.CompleteAsync([a]);
        app.Time.Advance(TimeSpan.FromMinutes(1));
        await app.Tasks.CompleteAsync([c, a]); // a keeps its time

        Assert.Equal([b], (await app.Tasks.ListOpenAsync(TaskContext.DefaultId)).Select(t => t.Id));
        Assert.Equal([c, a], (await app.Tasks.ListCompletedAsync(TaskContext.DefaultId)).Select(t => t.Id));

        await app.Tasks.UncompleteAsync(a);
        Assert.Equal([a, b], (await app.Tasks.ListOpenAsync(TaskContext.DefaultId)).Select(t => t.Id)); // back at its place
        Assert.Null((await app.Tasks.GetAsync(a))!.CompletedAt);
        Assert.Equal([c], (await app.Tasks.ListCompletedAsync(TaskContext.DefaultId)).Select(t => t.Id));
    }

    [Fact]
    public async Task Delete_and_restore()
    {
        await using var app = await CreateAsync();
        var id = await app.Tasks.CreateAsync(TaskContext.DefaultId, "A");

        Assert.True(await app.Tasks.DeleteAsync(id));
        Assert.Empty(await app.Tasks.ListOpenAsync(TaskContext.DefaultId));
        Assert.True((await app.PullAllAsync()).Last(e => e.Id == id).Deleted);

        await app.Tasks.RestoreAsync(id);
        Assert.Equal([id], (await app.Tasks.ListOpenAsync(TaskContext.DefaultId)).Select(t => t.Id));
    }

    [Fact]
    public async Task Reorder_places_a_task_between_its_neighbours()
    {
        await using var app = await CreateAsync();
        var a = await app.Tasks.CreateAsync(TaskContext.DefaultId, "A");
        var b = await app.Tasks.CreateAsync(TaskContext.DefaultId, "B");
        var c = await app.Tasks.CreateAsync(TaskContext.DefaultId, "C");

        await app.Tasks.ReorderAsync(c, a, b);
        Assert.Equal([a, c, b], (await app.Tasks.ListOpenAsync(TaskContext.DefaultId)).Select(t => t.Id));

        await app.Tasks.ReorderAsync(a, null, c);
        Assert.Equal([a, c, b], (await app.Tasks.ListOpenAsync(TaskContext.DefaultId)).Select(t => t.Id));

        await app.Tasks.ReorderAsync(a, b, null);
        Assert.Equal([c, b, a], (await app.Tasks.ListOpenAsync(TaskContext.DefaultId)).Select(t => t.Id));
    }

    [Fact]
    public async Task Reorder_renormalises_when_the_gap_is_too_small()
    {
        await using var app = await CreateAsync();
        var ids = new List<Guid>();
        foreach (var (title, position) in new[] { ("A", 0.0), ("B", 1e-9), ("C", 2.0) })
        {
            var id = Guid.CreateVersion7();
            await app.PushOneAsync(NewTask(id, title, extra: new() { ["position"] = position }));
            ids.Add(id);
        }

        await app.Tasks.ReorderAsync(ids[2], ids[0], ids[1]);

        var open = await app.Tasks.ListOpenAsync(TaskContext.DefaultId);
        Assert.Equal([ids[0], ids[2], ids[1]], open.Select(t => t.Id));
        Assert.Equal([0.0, 1.0, 2.0], open.Select(t => t.Position));
    }

    [Fact]
    public async Task Moving_between_tasks_contexts()
    {
        await using var app = await CreateAsync();
        var contexts = app.AllContexts.For(TaskContext.TypeName);
        var work = await contexts.CreateAsync("Arbeit");
        var there = await app.Tasks.CreateAsync(work, "Schon da");
        var id = await app.Tasks.CreateAsync(TaskContext.DefaultId, "Bericht");

        await app.Tasks.MoveAsync(id, work);

        Assert.Empty(await app.Tasks.ListOpenAsync(TaskContext.DefaultId));
        Assert.Equal([there, id], (await app.Tasks.ListOpenAsync(work)).Select(t => t.Id)); // at the end
        await Assert.ThrowsAsync<SyncRejectedException>(() => app.Tasks.MoveAsync(id, Context.DefaultId));
        Assert.Equal(work, (await app.Tasks.GetAsync(id))!.ContextId);

        await contexts.MoveAllAsync(work, TaskContext.DefaultId);
        Assert.Equal(2, (await app.Tasks.ListOpenAsync(TaskContext.DefaultId)).Count);
    }

    [Fact]
    public async Task A_tasks_context_with_tasks_cannot_be_deleted_even_if_all_are_done()
    {
        await using var app = await CreateAsync();
        var contexts = app.AllContexts.For(TaskContext.TypeName);
        var work = await contexts.CreateAsync("Arbeit");
        var id = await app.Tasks.CreateAsync(work, "Bericht");
        await app.Tasks.CompleteAsync([id]);

        Assert.False(await contexts.IsEmptyAsync(work));
        Assert.False(await contexts.TryDeleteAsync(work));

        await app.Tasks.DeleteAsync(id);
        Assert.True(await contexts.TryDeleteAsync(work));
        // core.context is not affected by tasks
        Assert.True(await app.Contexts.IsEmptyAsync(Context.DefaultId));
    }

    [Fact]
    public async Task A_new_title_clears_the_icon()
    {
        await using var app = await CreateAsync();
        var id = Guid.CreateVersion7();
        await app.PushOneAsync(NewTask(id, "Zahnarzt", extra: new() { ["icon"] = Current }));
        Assert.Equal(Current, (await app.Tasks.GetAsync(id))!.Icon);

        // From the web: only what changed is sent.
        await app.Tasks.UpdateAsync((await app.Tasks.GetAsync(id))!, new TaskEdit("Zahnarzt", "Beschreibung", 1, null));
        Assert.Equal(Current, (await app.Tasks.GetAsync(id))!.Icon);
        await app.Tasks.UpdateAsync((await app.Tasks.GetAsync(id))!, new TaskEdit("Zahnarzt anrufen", "Beschreibung", 1, null));
        Assert.Null((await app.Tasks.GetAsync(id))!.Icon);

        // From an app: the whole task, with the old icon.
        var task = (await app.Tasks.GetAsync(id))!;
        await app.PushOneAsync(TestApp.Edit(TaskItem.TypeName, id, task.Version, T0.AddHours(1), new() { ["icon"] = Current }));
        task = (await app.Tasks.GetAsync(id))!;
        var data = await PulledAsync(app, id);
        data["title"] = "Zahnarzt absagen";
        Assert.Equal(PushStatus.Accepted, (await app.PushOneAsync(TestApp.Edit(TaskItem.TypeName, id, task.Version, T0.AddHours(2), data))).Status);
        Assert.Null((await app.Tasks.GetAsync(id))!.Icon);

        // A new title with a different icon of its own keeps that one.
        task = (await app.Tasks.GetAsync(id))!;
        var other = IconSvg.Mark(ShoppingIconSvgTests.MilkClean);
        await app.PushOneAsync(TestApp.Edit(TaskItem.TypeName, id, task.Version, T0.AddHours(3), new() { ["title"] = "Milch", ["icon"] = other }));
        Assert.Equal(other, (await app.Tasks.GetAsync(id))!.Icon);
    }

    [Fact]
    public async Task A_write_on_an_old_copy_keeps_the_icon_unless_it_renames()
    {
        await using var app = await CreateAsync();
        var id = Guid.CreateVersion7();
        await app.PushOneAsync(NewTask(id, "Zahnarzt"));
        var old = (await app.Tasks.GetAsync(id))!.Version;
        await app.PushOneAsync(TestApp.Edit(TaskItem.TypeName, id, old, T0.AddMinutes(1), new() { ["icon"] = Current }));

        // An app that had not seen the icon sends the whole task without it.
        var r = await app.PushOneAsync(TestApp.Edit(TaskItem.TypeName, id, old, T0.AddMinutes(2), new()
        {
            ["title"] = "Zahnarzt", ["priority"] = 1, ["icon"] = null,
        }));
        Assert.Equal(PushStatus.Conflict, r.Status);
        var task = (await app.Tasks.GetAsync(id))!;
        Assert.Equal((1, Current), (task.Priority, task.Icon));

        await app.PushOneAsync(TestApp.Edit(TaskItem.TypeName, id, old, T0.AddMinutes(3), new() { ["title"] = "Zahnarzt anrufen", ["icon"] = null }));
        Assert.Null((await app.Tasks.GetAsync(id))!.Icon);
    }

    [Fact]
    public async Task A_delete_on_an_old_copy_wins_over_a_drawn_icon()
    {
        await using var app = await CreateAsync();
        var id = Guid.CreateVersion7();
        await app.PushOneAsync(NewTask(id, "Zahnarzt"));
        var old = (await app.Tasks.GetAsync(id))!;
        // The painter stores with the task's own time.
        await app.Sync.PushAsync([new PushEnvelope(TaskItem.TypeName, id, old.Version, old.ModifiedAt, false, new JsonObject { ["icon"] = Current })], PushOrigin.Local);

        await app.PushOneAsync(TestApp.Delete(TaskItem.TypeName, id, old.Version, T0.AddMinutes(5)));

        Assert.NotNull((await app.Tasks.GetAsync(id))!.DeletedAt);
    }

    [Fact]
    public async Task Clearing_the_icon_asks_for_a_new_one()
    {
        await using var app = await CreateAsync();
        var id = Guid.CreateVersion7();
        await app.PushOneAsync(NewTask(id, "Zahnarzt", extra: new() { ["icon"] = Current }));

        await app.Tasks.ClearIconAsync(id);

        Assert.Null((await app.Tasks.GetAsync(id))!.Icon);
    }
}

public sealed class TaskIconPainterTests
{
    /// <summary>Draws from a table by title (null = fails); counts the drawings. <see cref="During"/> runs while "the model draws".</summary>
    private sealed class FakeAi(Dictionary<string, string?> icons) : IStructuredAi
    {
        public List<string> Asked { get; } = [];
        public List<string> Prompts { get; } = [];
        public List<AiOptions> Options { get; } = [];
        public bool Enabled => true;
        public bool IsAvailable(AiOptions options) => true;
        public Func<Task>? During { get; set; }

        public async Task<JsonObject?> AskAsync(string instructions, string input, JsonObject schema, AiOptions options, CancellationToken ct = default)
        {
            if (!schema["properties"]!.AsObject().ContainsKey("svg")) return null; // the shopping classifier
            Asked.Add(input);
            Prompts.Add(instructions);
            Options.Add(options);
            if (During is { } during) await during();
            return icons.GetValueOrDefault(input) is { } svg ? new JsonObject { ["svg"] = svg } : null;
        }
    }

    private static readonly string Small = ShoppingIconSvgTests.Small;

    [Fact]
    public async Task Open_tasks_are_drawn_once_with_opus_and_the_tasks_prompt()
    {
        var ai = new FakeAi(new() { ["Zahnarzt anrufen"] = Small, ["Rasen mähen"] = Small });
        await using var app = await TasksTests.CreateAsync(ai);
        var open = await app.Tasks.CreateAsync(TaskContext.DefaultId, "Zahnarzt anrufen");
        var done = await app.Tasks.CreateAsync(TaskContext.DefaultId, "Rasen mähen");
        await app.Tasks.CompleteAsync([done]);

        Assert.Equal(1, await app.TaskPainter.RunAsync());
        Assert.Equal(0, await app.TaskPainter.RunAsync());

        Assert.Equal(["Zahnarzt anrufen"], ai.Asked);
        Assert.Equal(IconPainter.Options, ai.Options.Single());
        Assert.Contains("Aufgabenliste", ai.Prompts.Single());
        Assert.Equal(TasksTests.Current, (await app.Tasks.GetAsync(open))!.Icon);
        Assert.Null((await app.Tasks.GetAsync(done))!.Icon);
        Assert.Equal(0, await app.Painter.RunAsync()); // the shopping painter has nothing to do with tasks
    }

    [Fact]
    public async Task The_prompt_shares_the_style_and_names_every_allowed_attribute()
    {
        string[] notAsked = ["fx", "fy", "id", "offset", "stop-color", "stop-opacity", "gradientUnits", "gradientTransform", "spreadMethod"];
        foreach (var attribute in IconSvg.AllowedAttributes.Except(notAsked))
            Assert.Contains($" {attribute},", TaskIconPainter.Instructions.Replace("\n", " ").Replace(".", ","));
        var style = ShoppingIconPainter.Instructions[ShoppingIconPainter.Instructions.IndexOf("Stil:", StringComparison.Ordinal)..];
        Assert.EndsWith(style[style.IndexOf("- Kein Hintergrund", StringComparison.Ordinal)..], TaskIconPainter.Instructions);
        Assert.Contains("Zahnarzt", TaskIconPainter.Instructions);
        await Task.CompletedTask;
    }

    [Fact]
    public async Task The_task_painter_has_its_own_daily_cap()
    {
        var ai = new FakeAi(new() { ["A"] = Small, ["B"] = Small, ["C"] = Small, ["Milch"] = Small });
        await using var app = await TasksTests.CreateAsync(ai, new() { ["Notes:Ai:IconsPerDay"] = "0", ["Notes:Ai:TaskIconsPerDay"] = "2" });
        foreach (var title in new[] { "A", "B", "C" }) await app.Tasks.CreateAsync(TaskContext.DefaultId, title);
        await app.Shopping.AddAsync("Milch");

        Assert.Equal((0, 2), (app.Painter.PerDay, app.TaskPainter.PerDay));
        Assert.Equal(0, await app.Painter.RunAsync());
        Assert.Equal(2, await app.TaskPainter.RunAsync());
        Assert.Equal(0, await app.TaskPainter.RunAsync());
        Assert.Equal(["A", "B"], ai.Asked);

        app.Time.Advance(TimeSpan.FromDays(1));
        Assert.Equal(1, await app.TaskPainter.RunAsync());
    }

    [Fact]
    public async Task The_default_daily_cap_is_fifty()
    {
        await using var app = await TasksTests.CreateAsync(new FakeAi([]));
        Assert.Equal(50, app.TaskPainter.PerDay);
    }

    [Fact]
    public async Task Old_style_icons_are_redrawn_after_missing_ones_within_half_the_cap()
    {
        var ai = new FakeAi(new() { ["Alt 1"] = Small, ["Alt 2"] = Small, ["Neu"] = Small });
        await using var app = await TasksTests.CreateAsync(ai, new() { ["Notes:Ai:TaskIconsPerDay"] = "3" });
        Guid[] old = [Guid.CreateVersion7(), Guid.CreateVersion7()];
        await app.PushOneAsync(TasksTests.NewTask(old[0], "Alt 1", extra: new() { ["icon"] = Small })); // no style mark
        await app.PushOneAsync(TasksTests.NewTask(old[1], "Alt 2", extra: new() { ["icon"] = Small }));
        var current = Guid.CreateVersion7();
        await app.PushOneAsync(TasksTests.NewTask(current, "Aktuell", extra: new() { ["icon"] = TasksTests.Current }));
        await app.Tasks.CreateAsync(TaskContext.DefaultId, "Neu");

        Assert.Equal(3, await app.TaskPainter.RunAsync());

        // (3 + 1) / 2 = 2 redraws; the two old ones were created in the same instant, so their order is open.
        Assert.Equal("Neu", ai.Asked[0]);
        Assert.Equal(["Alt 1", "Alt 2"], ai.Asked.Skip(1).Order());
        Assert.True(IconSvg.IsCurrent((await app.Tasks.GetAsync(old[0]))!.Icon));
        Assert.True(IconSvg.IsCurrent((await app.Tasks.GetAsync(old[1]))!.Icon));
        Assert.Equal(TasksTests.Current, (await app.Tasks.GetAsync(current))!.Icon);
    }

    [Fact]
    public async Task Redraws_take_at_most_half_of_the_day()
    {
        var ai = new FakeAi(new() { ["Alt 1"] = Small, ["Alt 2"] = Small, ["Alt 3"] = Small });
        await using var app = await TasksTests.CreateAsync(ai, new() { ["Notes:Ai:TaskIconsPerDay"] = "4" });
        foreach (var title in new[] { "Alt 1", "Alt 2", "Alt 3" })
            await app.PushOneAsync(TasksTests.NewTask(Guid.CreateVersion7(), title, extra: new() { ["icon"] = Small }));

        Assert.Equal(2, await app.TaskPainter.RunAsync());
        Assert.Equal(2, ai.Asked.Distinct().Count()); // which two is open: created in the same instant
        Assert.Equal(2, ai.Asked.Count);
    }

    [Fact]
    public async Task A_task_renamed_while_drawing_gets_no_icon_of_its_old_title()
    {
        var ai = new FakeAi(new() { ["Zahnarzt"] = Small, ["Zahnarzt anrufen"] = Small });
        await using var app = await TasksTests.CreateAsync(ai);
        var id = await app.Tasks.CreateAsync(TaskContext.DefaultId, "Zahnarzt");
        ai.During = async () =>
        {
            ai.During = null;
            await app.Tasks.UpdateAsync((await app.Tasks.GetAsync(id))!, new TaskEdit("Zahnarzt anrufen", null, null, null));
        };

        Assert.Equal(0, await app.TaskPainter.RunAsync());
        Assert.Null((await app.Tasks.GetAsync(id))!.Icon);

        Assert.Equal(1, await app.TaskPainter.RunAsync()); // the new title is not waiting after the old one's "failure"
        Assert.Equal(["Zahnarzt", "Zahnarzt anrufen"], ai.Asked);
        Assert.Equal(TasksTests.Current, (await app.Tasks.GetAsync(id))!.Icon);
    }

    [Fact]
    public async Task A_task_completed_while_drawing_keeps_no_icon_and_is_not_drawn_again()
    {
        var ai = new FakeAi(new() { ["Zahnarzt"] = Small });
        await using var app = await TasksTests.CreateAsync(ai);
        var id = await app.Tasks.CreateAsync(TaskContext.DefaultId, "Zahnarzt");
        ai.During = async () => await app.Tasks.CompleteAsync([id]);

        Assert.Equal(0, await app.TaskPainter.RunAsync());
        Assert.Null((await app.Tasks.GetAsync(id))!.Icon);

        await app.Tasks.UncompleteAsync(id);
        ai.During = null;
        Assert.Equal(1, await app.TaskPainter.RunAsync());
    }

    [Fact]
    public async Task A_failed_drawing_waits()
    {
        var ai = new FakeAi(new() { ["Zahnarzt"] = null });
        await using var app = await TasksTests.CreateAsync(ai);
        await app.Tasks.CreateAsync(TaskContext.DefaultId, "Zahnarzt");

        await app.TaskPainter.RunAsync();
        await app.TaskPainter.RunAsync();
        Assert.Single(ai.Asked);

        app.Time.Advance(IconPainter.RetryAfter);
        await app.TaskPainter.RunAsync();
        Assert.Equal(2, ai.Asked.Count);
    }
}
