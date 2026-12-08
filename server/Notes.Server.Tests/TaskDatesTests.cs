using System.Text.Json.Nodes;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;
using Microsoft.Extensions.DependencyInjection;
using Notes.Core.Sync;
using Notes.Modules.Tasks;

namespace Notes.Server.Tests;

public sealed class TaskDatesTests
{
    private static async Task<TestApp> CreateAsync() => await TasksTests.CreateAsync();

    [Fact]
    public async Task A_planned_day_goes_both_ways_as_a_plain_date()
    {
        await using var app = await CreateAsync();
        var id = Guid.CreateVersion7();

        await app.PushOneAsync(TasksTests.NewTask(id, "Steuer", extra: new() { ["dueDate"] = "2026-12-24" }));

        var data = (await app.PullAllAsync()).Last(e => e.Id == id).Data!;
        Assert.Equal("2026-12-24", data["dueDate"]!.GetValue<string>());
        Assert.Equal(new DateOnly(2026, 12, 24), (await app.Tasks.GetAsync(id))!.DueDate);
    }

    [Theory]
    [InlineData("24.12.2026")]
    [InlineData("2026-12-24T10:00:00Z")]
    [InlineData("morgen")]
    public async Task Anything_but_a_day_is_refused(string value)
    {
        await using var app = await CreateAsync();

        var result = await app.PushOneAsync(TasksTests.NewTask(Guid.CreateVersion7(), "A", extra: new() { ["dueDate"] = value }));

        Assert.Equal(PushStatus.Rejected, result.Status);
        Assert.StartsWith(RejectReasons.InvalidData, result.Reason);
    }

    [Fact]
    public async Task Open_tasks_of_days_before_yesterday_move_to_yesterday_others_stay()
    {
        await using var app = await CreateAsync();
        var rescheduler = app.Services.GetRequiredService<TaskRescheduler>();
        var calendar = app.Services.GetRequiredService<TaskCalendar>();
        // 2026-11-20 12:00 UTC is 13:00 in Berlin.
        Assert.Equal(new DateOnly(2026, 11, 20), calendar.Today);
        var (past, done, future, none, yesterday) = (Guid.CreateVersion7(), Guid.CreateVersion7(), Guid.CreateVersion7(), Guid.CreateVersion7(), Guid.CreateVersion7());
        await app.PushOneAsync(TasksTests.NewTask(past, "Gestern", extra: new() { ["dueDate"] = "2026-11-18" }));
        await app.PushOneAsync(TasksTests.NewTask(done, "Erledigt", extra: new() { ["dueDate"] = "2026-11-18", ["completedAt"] = "2026-11-19T08:00:00.000Z" }));
        await app.PushOneAsync(TasksTests.NewTask(future, "Später", extra: new() { ["dueDate"] = "2026-11-21" }));
        await app.PushOneAsync(TasksTests.NewTask(none, "Irgendwann"));
        await app.PushOneAsync(TasksTests.NewTask(yesterday, "Gestern geplant", extra: new() { ["dueDate"] = "2026-11-19" }));

        Assert.Equal(1, await rescheduler.RunAsync());

        // Yesterday (shown as today everywhere): a device behind the server's zone may still be on that day.
        Assert.Equal(new DateOnly(2026, 11, 19), (await app.Tasks.GetAsync(past))!.DueDate);
        Assert.Equal(new DateOnly(2026, 11, 19), (await app.Tasks.GetAsync(yesterday))!.DueDate);
        Assert.Equal(new DateOnly(2026, 11, 18), (await app.Tasks.GetAsync(done))!.DueDate);
        Assert.Equal(new DateOnly(2026, 11, 21), (await app.Tasks.GetAsync(future))!.DueDate);
        Assert.Null((await app.Tasks.GetAsync(none))!.DueDate);
        Assert.Equal(0, await rescheduler.RunAsync());
    }

    [Fact]
    public async Task Saving_a_task_of_a_past_day_unchanged_keeps_its_day()
    {
        await using var app = await CreateAsync();
        var calendar = app.Services.GetRequiredService<TaskCalendar>();
        var id = Guid.CreateVersion7();
        await app.PushOneAsync(TasksTests.NewTask(id, "Steuer", extra: new() { ["dueDate"] = "2026-11-19" }));
        var shown = (await app.Tasks.GetAsync(id))!;

        // The dialog shows yesterday as today and saves what it shows.
        await app.Tasks.UpdateAsync(shown, new TaskEdit("Steuern", null, null, calendar.Effective(shown.DueDate)));
        Assert.Equal(new DateOnly(2026, 11, 19), (await app.Tasks.GetAsync(id))!.DueDate);

        await app.Tasks.UpdateAsync((await app.Tasks.GetAsync(id))!, new TaskEdit("Steuern", null, null, new DateOnly(2026, 11, 22)));
        Assert.Equal(new DateOnly(2026, 11, 22), (await app.Tasks.GetAsync(id))!.DueDate);
    }

    [Fact]
    public async Task The_day_follows_the_time_zone_not_UTC()
    {
        await using var app = await CreateAsync();
        var calendar = app.Services.GetRequiredService<TaskCalendar>();

        app.Time.Now = new DateTimeOffset(2026, 11, 20, 23, 30, 0, TimeSpan.Zero); // 00:30 on the 21st in Berlin

        Assert.Equal(new DateOnly(2026, 11, 21), calendar.Today);
        Assert.Equal(TimeSpan.FromHours(23.5), calendar.UntilTomorrow);
    }

    [Fact]
    public async Task Labels_read_like_a_calendar()
    {
        await using var app = await CreateAsync();
        var calendar = app.Services.GetRequiredService<TaskCalendar>();
        var today = calendar.Today; // Friday, 2026-11-20

        Assert.Equal("Heute", calendar.Label(today.AddDays(-3)));
        Assert.Equal("Heute", calendar.Label(today));
        Assert.Equal("Morgen", calendar.Label(today.AddDays(1)));
        Assert.Equal("Sonntag", calendar.Label(today.AddDays(2)));
        Assert.Equal("Donnerstag", calendar.Label(today.AddDays(6)));
        Assert.Equal("27.11.", calendar.Label(today.AddDays(7)));
        Assert.Equal("04.01.2027", calendar.Label(new DateOnly(2027, 1, 4)));
    }

    [Fact]
    public async Task The_dialog_saves_a_day_and_clears_it()
    {
        await using var app = await CreateAsync();
        var id = await app.Tasks.CreateAsync(TaskContext.DefaultId, "Bericht", dueDate: new DateOnly(2026, 11, 22));
        var task = (await app.Tasks.GetAsync(id))!;
        Assert.Equal(new DateOnly(2026, 11, 22), task.DueDate);

        await app.Tasks.UpdateAsync(task, new TaskEdit("Bericht", null, null, null));

        Assert.Null((await app.Tasks.GetAsync(id))!.DueDate);
    }

    [Fact]
    public async Task The_update_moves_days_kept_as_unknown_fields_into_the_column()
    {
        await using var app = await CreateAsync();
        var home = TaskContext.DefaultId;
        var day = await app.Tasks.CreateAsync(home, "Steuer");
        var odd = await app.Tasks.CreateAsync(home, "Bald");
        await using (var db = await app.Db.CreateDbContextAsync())
        {
            // As kept by the version before: the day was an unknown field.
            await db.GetService<IMigrator>().MigrateAsync("20261207174347_AddTasks");
            await db.Database.ExecuteSqlAsync($"UPDATE tasks_task SET ExtraJson = '{{\"dueDate\":\"2027-05-31\"}}' WHERE Id = {day}");
            await db.Database.ExecuteSqlAsync($"UPDATE tasks_task SET ExtraJson = '{{\"dueDate\":\"2027-02-30\",\"labels\":1}}' WHERE Id = {odd}");
            await db.Database.MigrateAsync();
        }

        Assert.Equal(new DateOnly(2027, 5, 31), (await app.Tasks.GetAsync(day))!.DueDate);
        Assert.Null((await app.Tasks.GetAsync(odd))!.DueDate);
        await using (var db = await app.Db.CreateDbContextAsync())
        {
            Assert.Null((await db.Set<TaskItem>().SingleAsync(t => t.Id == day)).ExtraJson);
            Assert.Contains("2027-02-30", (await db.Set<TaskItem>().SingleAsync(t => t.Id == odd)).ExtraJson);
        }
    }

    [Fact]
    public void Views_are_told_shortly_after_every_midnight()
    {
        // 22:30 UTC = 23:30 in Berlin: the day turns in half an hour.
        var time = new TimerTime { Now = new DateTimeOffset(2026, 11, 20, 22, 30, 0, TimeSpan.Zero) };
        var calendar = new TaskCalendar(time, TimeZoneInfo.FindSystemTimeZoneById("Europe/Berlin"));
        var days = new List<DateOnly>();

        using var subscription = calendar.EveryNewDay(() => days.Add(calendar.Today));
        Assert.Equal(TimeSpan.FromMinutes(30) + TimeSpan.FromSeconds(1), time.Timer!.Due);

        time.Now += time.Timer.Due;
        time.Timer.Fire();
        Assert.Equal([new DateOnly(2026, 11, 21)], days);
        // Re-armed for the next midnight.
        Assert.Equal(TimeSpan.FromHours(24), time.Timer.Due);
    }

    private sealed class TimerTime : TimeProvider
    {
        public DateTimeOffset Now { get; set; }
        public FakeTimer? Timer { get; private set; }
        public override DateTimeOffset GetUtcNow() => Now;
        public override ITimer CreateTimer(TimerCallback callback, object? state, TimeSpan dueTime, TimeSpan period) =>
            Timer = new FakeTimer(() => callback(state)) { Due = dueTime };
    }

    private sealed class FakeTimer(Action fire) : ITimer
    {
        public TimeSpan Due { get; set; }
        public void Fire() => fire();
        public bool Change(TimeSpan dueTime, TimeSpan period) { Due = dueTime; return true; }
        public void Dispose() { }
        public ValueTask DisposeAsync() => ValueTask.CompletedTask;
    }
}
