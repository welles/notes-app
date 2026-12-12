using System.Text.Json.Nodes;
using Notes.Core.Sync;
using Notes.Modules.Tasks;

namespace Notes.Server.Tests;

/// <summary>What the web saves for reminders (task dialog) and places (page "Orte").</summary>
public sealed class TaskReminderWebTests
{
    private static async Task<(TestApp App, Guid Id)> WithTaskAsync(JsonNode? reminders = null)
    {
        var app = await TasksTests.CreateAsync();
        var id = Guid.CreateVersion7();
        Assert.Equal(PushStatus.Accepted, (await app.PushOneAsync(TasksTests.NewTask(id, "Zahnarzt", extra: new() { ["reminders"] = reminders, ["dueDate"] = "2026-11-25" }))).Status);
        return (app, id);
    }

    [Fact]
    public async Task The_dialog_saves_reminders_and_keeps_unknown_ones()
    {
        var (app, id) = await WithTaskAsync(JsonNode.Parse("""[{"type":"weather","when":"rain"},{"type":"due","time":"08:00","x":1}]"""));
        await using var _ = app;
        var shown = (await app.Tasks.GetAsync(id))!;

        await app.Tasks.UpdateAsync(shown, new TaskEdit("Zahnarzt", null, null, new DateOnly(2026, 11, 25),
            Reminders: [.. shown.Reminders, new AtReminder(new DateTime(2026, 11, 24, 18, 30, 0))]));

        Assert.Equal("""[{"type":"weather","when":"rain"},{"type":"due","time":"08:00","x":1},{"type":"at","at":"2026-11-24T18:30"}]""",
            (await app.Tasks.GetAsync(id))!.RemindersJson);
    }

    [Fact]
    public async Task Unchanged_reminders_are_not_sent_so_one_set_elsewhere_meanwhile_stays()
    {
        var (app, id) = await WithTaskAsync();
        await using var _ = app;
        var shown = (await app.Tasks.GetAsync(id))!;
        // Another device adds one while the dialog is open.
        await app.PushOneAsync(new PushEnvelope(TaskItem.TypeName, id, shown.Version, shown.ModifiedAt.AddSeconds(1), false,
            new JsonObject { ["reminders"] = JsonNode.Parse("""[{"type":"due","time":"07:00"}]""") }));

        await app.Tasks.UpdateAsync(shown, new TaskEdit("Zahnarzt anrufen", null, null, new DateOnly(2026, 11, 25), Reminders: shown.Reminders));

        var task = (await app.Tasks.GetAsync(id))!;
        Assert.Equal("Zahnarzt anrufen", task.Title);
        Assert.Equal([new DueReminder(new TimeOnly(7, 0))], task.Reminders);
    }

    [Fact]
    public async Task Removing_the_last_reminder_removes_the_field()
    {
        var (app, id) = await WithTaskAsync(JsonNode.Parse("""[{"type":"due","time":"08:00"}]"""));
        await using var _ = app;

        await app.Tasks.UpdateAsync((await app.Tasks.GetAsync(id))!, new TaskEdit("Zahnarzt", null, null, new DateOnly(2026, 11, 25), Reminders: []));

        Assert.Null((await app.Tasks.GetAsync(id))!.RemindersJson);
        Assert.False((await app.PullAllAsync()).Last(e => e.Id == id).Data!.ContainsKey("reminders"));
    }

    [Fact]
    public void Entries_not_understood_are_counted()
    {
        Assert.Equal(0, TaskReminders.Unknown(null));
        Assert.Equal(2, TaskReminders.Unknown("""[{"type":"weather"},{"type":"due","time":"08:00"},{"type":"place","placeId":"019a9c00-0000-7000-8000-00000000f001","on":"near"}]"""));
    }

    [Fact]
    public void Past_reminders()
    {
        var now = new DateTime(2026, 11, 20, 10, 0, 0);
        Assert.True(TaskReminders.IsPast(new AtReminder(now.AddMinutes(-1)), null, now));
        Assert.False(TaskReminders.IsPast(new AtReminder(now), null, now));
        Assert.True(TaskReminders.IsPast(new DueReminder(new TimeOnly(9, 0)), new DateOnly(2026, 11, 20), now));
        Assert.False(TaskReminders.IsPast(new DueReminder(new TimeOnly(9, 0)), null, now));
        Assert.False(TaskReminders.IsPast(new PlaceReminder(Guid.NewGuid(), "arrive"), null, now));
    }

    [Fact]
    public async Task Places_are_created_unset_then_set_renamed_reordered_deleted_and_restored()
    {
        await using var app = await TasksTests.CreateAsync();
        var home = await app.Places.CreateAsync("  Zuhause ");
        var work = await app.Places.CreateAsync("Arbeit");

        Assert.True(await app.Places.SetLocationAsync(home, (52.5200081234, 13.40495)));
        await app.Places.SetRadiusAsync(home, 20);
        await app.Places.SetAddressAsync(home, "  ");
        await app.Places.RenameAsync(work, "Büro");
        await app.Places.RenameAsync(work, "   ");
        await app.Places.ReorderAsync([work, home]);

        var places = await app.Places.ListAsync();
        Assert.Equal(["Büro", "Zuhause"], places.Select(p => p.Name));
        var h = places[1];
        Assert.True(h.IsSet);
        Assert.Equal(52.520008, h.Latitude);
        Assert.Equal(TaskPlace.MinRadius, h.Radius);
        Assert.Null(h.Address);
        Assert.False(places[0].IsSet);

        await app.Places.SetLocationAsync(home, null);
        Assert.False((await app.Places.ListAsync()).Single(p => p.Id == home).IsSet);

        await app.Places.DeleteAsync(work);
        Assert.False(await app.Places.SetLocationAsync(work, (1, 2)));
        Assert.Equal(["Zuhause"], (await app.Places.NamesAsync()).Values);
        await app.Places.RestoreAsync(work);
        Assert.Equal(2, (await app.Places.ListAsync()).Count);
    }
}
