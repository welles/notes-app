using System.Text.Json.Nodes;
using Notes.Core.Sync;
using Notes.Modules.Tasks;

namespace Notes.Server.Tests;

/// <summary>Recurring tasks in the sync and the service. Today is Friday 2026-11-20 (Berlin); the Mondays around it: 16th, 23rd, 30th.</summary>
public sealed class TaskRecurrenceTests
{
    private static readonly DateOnly Friday = new(2026, 11, 20);

    private static JsonObject Weekly(string rule = "FREQ=WEEKLY;BYDAY=MO", string from = "due", string start = "2026-11-16", int? remaining = null)
    {
        var o = new JsonObject { ["rule"] = rule, ["from"] = from, ["start"] = start };
        if (remaining is { } n) o["remaining"] = n;
        return o;
    }

    private static async Task<(TestApp App, Guid Id)> WithTaskAsync(JsonObject? recurrence, string? due = "2026-11-16")
    {
        var app = await TasksTests.CreateAsync();
        var id = Guid.CreateVersion7();
        var extra = new JsonObject { ["recurrence"] = recurrence };
        if (due is not null) extra["dueDate"] = due;
        Assert.Equal(PushStatus.Accepted, (await app.PushOneAsync(TasksTests.NewTask(id, "Müll rausbringen", extra: extra))).Status);
        return (app, id);
    }

    private static async Task<JsonObject> PulledAsync(TestApp app, Guid id) => (await app.PullAllAsync()).Last(e => e.Id == id).Data!;

    [Fact]
    public async Task A_recurrence_round_trips_with_its_rule_normalised_and_unknown_fields_kept()
    {
        var (app, id) = await WithTaskAsync(new JsonObject
        {
            ["rule"] = "freq=weekly;byday=th,mo", ["from"] = "due", ["start"] = "2026-11-16", ["input"] = "montags und donnerstags", ["later"] = 1,
        });
        await using var _ = app;

        var data = await PulledAsync(app, id);

        Assert.Equal("""{"rule":"FREQ=WEEKLY;BYDAY=MO,TH","from":"due","start":"2026-11-16","input":"montags und donnerstags","later":1}""",
            data["recurrence"]!.ToJsonString());
        Assert.False(data.ContainsKey("lastDoneAt"));
        Assert.Equal("Jeden Mo und Do", (await app.Tasks.GetAsync(id))!.Recurrence!.Label());
    }

    [Fact]
    public async Task A_task_without_recurrence_is_written_as_before()
    {
        var (app, id) = await WithTaskAsync(null);
        await using var _ = app;

        var data = await PulledAsync(app, id);

        Assert.False(data.ContainsKey("recurrence"));
        Assert.False(data.ContainsKey("lastDoneAt"));
    }

    public static TheoryData<string> InvalidRecurrences => new()
    {
        """ "FREQ=DAILY" """,
        """{"from":"due","start":"2026-11-16"}""",
        """{"rule":"jeden Tag","from":"due","start":"2026-11-16"}""",
        """{"rule":"FREQ=DAILY","start":"2026-11-16"}""",
        """{"rule":"FREQ=DAILY","from":"","start":"2026-11-16"}""",
        """{"rule":"FREQ=DAILY","from":"due","start":"16.11.2026"}""",
        """{"rule":"FREQ=DAILY","from":"due","start":"2026-11-16","remaining":0}""",
        """{"rule":"FREQ=DAILY","from":"due","start":"2026-11-16","remaining":1.5}""",
        """{"rule":"FREQ=DAILY","from":"due","start":"2026-11-16","input":7}""",
    };

    [Theory]
    [MemberData(nameof(InvalidRecurrences))]
    public async Task Invalid_recurrences_are_rejected(string json)
    {
        await using var app = await TasksTests.CreateAsync();

        var result = await app.PushOneAsync(TasksTests.NewTask(Guid.CreateVersion7(), "A", extra: new() { ["recurrence"] = JsonNode.Parse(json) }));

        Assert.Equal(PushStatus.Rejected, result.Status);
        Assert.StartsWith(RejectReasons.InvalidData, result.Reason);
    }

    [Fact]
    public async Task Ticking_off_moves_a_recurring_task_to_its_next_day_and_keeps_it_open()
    {
        var (app, id) = await WithTaskAsync(Weekly());
        await using var _ = app;

        var tick = Assert.Single(await app.Tasks.CompleteAsync([id]));

        var task = (await app.Tasks.GetAsync(id))!;
        Assert.Equal(new DateOnly(2026, 11, 23), tick.Next);
        Assert.Equal((null, new DateOnly(2026, 11, 23), app.Time.UtcNow), (task.CompletedAt, task.DueDate, task.LastDoneAt));
        Assert.Contains(await app.Tasks.ListOpenAsync(TaskContext.DefaultId), t => t.Id == id);
        Assert.Empty(await app.Tasks.ListCompletedAsync(TaskContext.DefaultId));
    }

    [Fact]
    public async Task Undoing_a_tick_brings_back_day_and_last_done()
    {
        var (app, id) = await WithTaskAsync(Weekly(remaining: 3));
        await using var _ = app;
        var tick = Assert.Single(await app.Tasks.CompleteAsync([id]));
        Assert.Equal(2, (await app.Tasks.GetAsync(id))!.Recurrence!.Remaining);

        await app.Tasks.UndoTickAsync(tick);

        var task = (await app.Tasks.GetAsync(id))!;
        Assert.Equal((new DateOnly(2026, 11, 16), null, 3), (task.DueDate, task.LastDoneAt, task.Recurrence!.Remaining));
    }

    [Fact]
    public async Task Undoing_an_earlier_tick_does_not_undo_a_later_one()
    {
        var (app, id) = await WithTaskAsync(Weekly(remaining: 3));
        await using var _ = app;
        var first = Assert.Single(await app.Tasks.CompleteAsync([id]));
        await app.Tasks.CompleteAsync([id]);

        await app.Tasks.UndoTickAsync(first);

        var task = (await app.Tasks.GetAsync(id))!;
        Assert.Equal((new DateOnly(2026, 11, 30), 1), (task.DueDate, task.Recurrence!.Remaining));
    }

    [Fact]
    public async Task The_last_time_finishes_it()
    {
        var (app, id) = await WithTaskAsync(Weekly(remaining: 2));
        await using var _ = app;

        await app.Tasks.CompleteAsync([id]);
        Assert.Null((await app.Tasks.GetAsync(id))!.CompletedAt);
        var last = Assert.Single(await app.Tasks.CompleteAsync([id]));

        var task = (await app.Tasks.GetAsync(id))!;
        Assert.Null(last.Next);
        Assert.Equal(app.Time.UtcNow, task.CompletedAt);
        Assert.Equal(task.CompletedAt, task.LastDoneAt);
        Assert.Equal(1, task.Recurrence!.Remaining);
    }

    [Fact]
    public async Task A_rule_this_version_does_not_understand_is_finished_by_ticking_off()
    {
        var (app, id) = await WithTaskAsync(Weekly(rule: "FREQ=WEEKLY;BYHOLIDAY=SKIP"));
        await using var _ = app;

        await app.Tasks.CompleteAsync([id]);

        var task = (await app.Tasks.GetAsync(id))!;
        Assert.NotNull(task.CompletedAt);
        Assert.Equal("FREQ=WEEKLY;BYHOLIDAY=SKIP", task.Recurrence!.Rule);
        Assert.Equal(RecurrenceLabel.Unknown, task.Recurrence.Label());
    }

    [Fact]
    public async Task Finishing_for_good_puts_it_on_the_done_list_and_reopening_keeps_the_recurrence()
    {
        var (app, id) = await WithTaskAsync(Weekly());
        await using var _ = app;

        await app.Tasks.FinishAsync(id);

        var done = Assert.Single(await app.Tasks.ListCompletedAsync(TaskContext.DefaultId));
        Assert.Equal((app.Time.UtcNow, app.Time.UtcNow, new DateOnly(2026, 11, 16)), (done.CompletedAt, done.LastDoneAt, done.DueDate));

        await app.Tasks.UncompleteAsync(id);
        var task = (await app.Tasks.GetAsync(id))!;
        Assert.Null(task.CompletedAt);
        Assert.NotNull(task.Recurrence);
    }

    [Fact]
    public async Task Undoing_finishing_brings_back_the_last_done_before()
    {
        var (app, id) = await WithTaskAsync(Weekly());
        await using var _ = app;
        await app.Tasks.CompleteAsync([id]);
        var before = (await app.Tasks.GetAsync(id))!.LastDoneAt;
        app.Time.Advance(TimeSpan.FromMinutes(5));

        await app.Tasks.FinishAsync(id);
        await app.Tasks.UndoFinishAsync(id, before);

        var task = (await app.Tasks.GetAsync(id))!;
        Assert.Equal((null, before), (task.CompletedAt, task.LastDoneAt));
    }

    [Fact]
    public async Task An_older_app_ticking_off_moves_it_on_too()
    {
        var (app, id) = await WithTaskAsync(Weekly(remaining: 5));
        await using var _ = app;
        var stored = (await app.Tasks.GetAsync(id))!;
        // An older app sends the whole task with completedAt, and recurrence as it got it.
        var data = await PulledAsync(app, id);
        data["completedAt"] = "2026-11-20T09:00:00.000Z";

        Assert.Equal(PushStatus.Accepted, (await app.PushOneAsync(TestApp.Edit(TaskItem.TypeName, id, stored.Version, app.Time.UtcNow, data))).Status);

        var task = (await app.Tasks.GetAsync(id))!;
        Assert.Equal((null, new DateOnly(2026, 11, 23)), (task.CompletedAt, task.DueDate));
        Assert.Equal(new DateTime(2026, 11, 20, 9, 0, 0, DateTimeKind.Utc), task.LastDoneAt);
        Assert.Equal(4, task.Recurrence!.Remaining);
    }

    [Fact]
    public async Task A_remaining_written_as_a_decimal_is_stored_as_a_whole_number()
    {
        var recurrence = Weekly();
        recurrence["remaining"] = JsonNode.Parse("5.0");
        var (app, id) = await WithTaskAsync(recurrence);
        await using var _ = app;

        Assert.Equal("5", (await PulledAsync(app, id))["recurrence"]!["remaining"]!.ToJsonString());
        Assert.Equal(new DateOnly(2026, 11, 23), Assert.Single(await app.Tasks.CompleteAsync([id])).Next);
    }

    [Fact]
    public async Task An_older_app_ticking_off_a_task_still_waiting_for_the_AI_ends_the_wait()
    {
        var (app, id) = await WithTaskAsync(Weekly());
        await using var _ = app;
        var data = await PulledAsync(app, id);
        (data["input"], data["inputPending"]) = ("Müll rausbringen jeden Montag", true);
        await app.PushOneAsync(TestApp.Edit(TaskItem.TypeName, id, data["version"]!.GetValue<long>(), app.Time.UtcNow, data.DeepClone().AsObject()));
        data = await PulledAsync(app, id);
        data["completedAt"] = "2026-11-20T09:00:00.000Z";

        app.Time.Advance(TimeSpan.FromMinutes(1));
        await app.PushOneAsync(TestApp.Edit(TaskItem.TypeName, id, data["version"]!.GetValue<long>(), app.Time.UtcNow, data));

        var task = (await app.Tasks.GetAsync(id))!;
        Assert.Equal((null, new DateOnly(2026, 11, 23), false), (task.CompletedAt, task.DueDate, task.InputPending));
    }

    [Fact]
    public async Task An_older_app_sending_its_ticked_copy_once_more_does_not_finish_it()
    {
        var (app, id) = await WithTaskAsync(Weekly());
        await using var _ = app;
        var data = await PulledAsync(app, id);
        data["completedAt"] = "2026-11-20T09:00:00.000Z";
        await app.PushOneAsync(TestApp.Edit(TaskItem.TypeName, id, data["version"]!.GetValue<long>(), app.Time.UtcNow, data.DeepClone().AsObject()));

        // Again, before it pulled the move: as a stale copy and on the current version.
        data["description"] = "Gelbe Tonne";
        await app.PushOneAsync(TestApp.Edit(TaskItem.TypeName, id, data["version"]!.GetValue<long>(), app.Time.UtcNow.AddMinutes(1), data.DeepClone().AsObject()));
        var current = (await app.Tasks.GetAsync(id))!;
        await app.PushOneAsync(TestApp.Edit(TaskItem.TypeName, id, current.Version, app.Time.UtcNow.AddMinutes(2), data.DeepClone().AsObject()));

        var task = (await app.Tasks.GetAsync(id))!;
        Assert.Equal((null, new DateOnly(2026, 11, 23), "Gelbe Tonne"), (task.CompletedAt, task.DueDate, task.Description));
        Assert.Equal(new DateTime(2026, 11, 20, 9, 0, 0, DateTimeKind.Utc), task.LastDoneAt);
    }

    [Fact]
    public async Task An_older_app_ticking_off_an_old_copy_moves_it_on_too()
    {
        var (app, id) = await WithTaskAsync(Weekly());
        await using var _ = app;
        var old = await PulledAsync(app, id);
        await app.Tasks.SetPriorityAsync(id, 1);
        old["completedAt"] = "2026-11-20T13:00:00.000Z";

        await app.PushOneAsync(TestApp.Edit(TaskItem.TypeName, id, old["version"]!.GetValue<long>(), app.Time.UtcNow.AddHours(1), old));

        var task = (await app.Tasks.GetAsync(id))!;
        Assert.Equal((null, new DateOnly(2026, 11, 23)), (task.CompletedAt, task.DueDate));
    }

    [Fact]
    public async Task An_app_that_knows_recurrences_finishes_it_with_last_done_equal_to_completed()
    {
        var (app, id) = await WithTaskAsync(Weekly());
        await using var _ = app;
        var stored = (await app.Tasks.GetAsync(id))!;

        await app.PushOneAsync(TestApp.Edit(TaskItem.TypeName, id, stored.Version, app.Time.UtcNow, new JsonObject
        {
            ["completedAt"] = "2026-11-20T09:00:00.000Z", ["lastDoneAt"] = "2026-11-20T09:00:00.000Z",
        }));

        Assert.NotNull((await app.Tasks.GetAsync(id))!.CompletedAt);
    }

    [Fact]
    public async Task Skipping_moves_it_on_without_counting_as_done()
    {
        var (app, id) = await WithTaskAsync(Weekly());
        await using var _ = app;

        Assert.True(await app.Tasks.SkipAsync(id));

        var task = (await app.Tasks.GetAsync(id))!;
        Assert.Equal((new DateOnly(2026, 11, 23), null, null), (task.DueDate, task.LastDoneAt, task.CompletedAt));
    }

    [Fact]
    public async Task Skipping_the_last_time_moves_it_on_and_keeps_it()
    {
        var (app, id) = await WithTaskAsync(Weekly(remaining: 1));
        await using var _ = app;

        Assert.True(await app.Tasks.SkipAsync(id));

        var task = (await app.Tasks.GetAsync(id))!;
        Assert.Equal((new DateOnly(2026, 11, 23), 1), (task.DueDate, task.Recurrence!.Remaining));
    }

    [Fact]
    public async Task Counted_from_done_it_moves_on_from_today()
    {
        var (app, id) = await WithTaskAsync(Weekly(rule: "FREQ=DAILY;INTERVAL=30", from: "done"), due: "2026-12-01");
        await using var _ = app;

        await app.Tasks.CompleteAsync([id]);

        Assert.Equal(Friday.AddDays(30), (await app.Tasks.GetAsync(id))!.DueDate);
    }

    [Fact]
    public async Task The_dialog_saves_a_recurrence_only_when_it_was_edited()
    {
        var (app, id) = await WithTaskAsync(Weekly());
        await using var _ = app;
        var shown = (await app.Tasks.GetAsync(id))!;

        // Unedited: stays, even if the dialog passes none.
        await app.Tasks.UpdateAsync(shown, new TaskEdit("Müll rausbringen", null, null, shown.DueDate));
        Assert.NotNull((await app.Tasks.GetAsync(id))!.Recurrence);

        var werktags = new TaskRecurrence("FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR", "due", Friday, null, "werktags");
        await app.Tasks.UpdateAsync(shown, new TaskEdit("Müll rausbringen", null, null, Friday, werktags, RecurrenceEdited: true));
        var task = (await app.Tasks.GetAsync(id))!;
        Assert.Equal(werktags, task.Recurrence); // the day stays: the past one is shown (and saved) as today

        await app.Tasks.UpdateAsync(task, new TaskEdit("Müll rausbringen", null, null, Friday, null, RecurrenceEdited: true));
        Assert.Null((await app.Tasks.GetAsync(id))!.RecurrenceJson);
    }

    [Fact]
    public async Task Setting_a_recurrence_on_a_task_without_a_day_gives_it_the_first_one_and_removing_the_day_removes_it()
    {
        var (app, id) = await WithTaskAsync(null, due: null);
        await using var _ = app;

        await app.Tasks.SetRecurrenceAsync(id, new TaskRecurrence("FREQ=WEEKLY;BYDAY=MO", TaskRecurrence.FromDue, Friday).Anchored());

        var task = (await app.Tasks.GetAsync(id))!;
        Assert.Equal(new DateOnly(2026, 11, 23), task.DueDate);
        Assert.Equal(new DateOnly(2026, 11, 23), task.Recurrence!.Start);

        await app.Tasks.UpdateAsync(task, new TaskEdit(task.Title, null, null, null));
        task = (await app.Tasks.GetAsync(id))!;
        Assert.Equal((null, null), (task.DueDate, task.RecurrenceJson));
    }

    [Fact]
    public void An_end_day_is_set_and_removed_keeping_the_rest_of_the_rule()
    {
        var daily = new TaskRecurrence("FREQ=WEEKLY;BYDAY=MO", TaskRecurrence.FromDue, new(2026, 11, 23), 3, "jeden Montag");

        var ending = daily.WithUntil(new(2026, 12, 31));
        Assert.Equal(daily with { Rule = "FREQ=WEEKLY;BYDAY=MO;UNTIL=20261231" }, ending);
        Assert.Equal("Jeden Montag, bis 31.12.2026, noch 3×", ending.Label());
        Assert.Null(ending.Next(new(2026, 12, 28), new(2026, 12, 28)));

        // The words named the end: they no longer fit.
        Assert.Equal(daily with { Input = null }, (ending with { Input = "jeden Montag bis Jahresende" }).WithUntil(null));

        // An end set here, changed or removed again: the words named none and stay.
        Assert.Equal(daily, ending.WithUntil(new(2027, 1, 31)).WithUntil(null));

        var unknown = new TaskRecurrence("FREQ=HOURLY", TaskRecurrence.FromDue, new(2026, 11, 23));
        Assert.Same(unknown, unknown.WithUntil(new(2026, 12, 31)));
    }
}
