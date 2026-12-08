using System.Text.Json.Nodes;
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
    public async Task Open_tasks_of_past_days_move_to_today_others_stay()
    {
        await using var app = await CreateAsync();
        var rescheduler = app.Services.GetRequiredService<TaskRescheduler>();
        var calendar = app.Services.GetRequiredService<TaskCalendar>();
        // 2026-11-20 12:00 UTC is 13:00 in Berlin.
        Assert.Equal(new DateOnly(2026, 11, 20), calendar.Today);
        var (past, done, future, none) = (Guid.CreateVersion7(), Guid.CreateVersion7(), Guid.CreateVersion7(), Guid.CreateVersion7());
        await app.PushOneAsync(TasksTests.NewTask(past, "Gestern", extra: new() { ["dueDate"] = "2026-11-18" }));
        await app.PushOneAsync(TasksTests.NewTask(done, "Erledigt", extra: new() { ["dueDate"] = "2026-11-18", ["completedAt"] = "2026-11-19T08:00:00.000Z" }));
        await app.PushOneAsync(TasksTests.NewTask(future, "Später", extra: new() { ["dueDate"] = "2026-11-21" }));
        await app.PushOneAsync(TasksTests.NewTask(none, "Irgendwann"));

        Assert.Equal(1, await rescheduler.RunAsync());

        Assert.Equal(new DateOnly(2026, 11, 20), (await app.Tasks.GetAsync(past))!.DueDate);
        Assert.Equal(new DateOnly(2026, 11, 18), (await app.Tasks.GetAsync(done))!.DueDate);
        Assert.Equal(new DateOnly(2026, 11, 21), (await app.Tasks.GetAsync(future))!.DueDate);
        Assert.Null((await app.Tasks.GetAsync(none))!.DueDate);
        Assert.Equal(0, await rescheduler.RunAsync());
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
}
