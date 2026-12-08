using System.Text.Json.Nodes;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;
using Notes.Core.Data;
using Notes.Core.Sync;

namespace Notes.Modules.Tasks;

/// <summary>
/// No task stays planned for an old day: open tasks of days before yesterday are moved to yesterday, right after
/// midnight and every
/// hour (a day that came in from an app that was offline).
/// </summary>
public sealed class TaskRescheduler(IDbContextFactory<NotesDbContext> dbFactory, SyncService sync, TaskCalendar calendar)
{
    /// <summary>One pass. Returns how many tasks were moved.</summary>
    public async Task<int> RunAsync(CancellationToken ct = default)
    {
        // Yesterday, not today: a device whose zone is behind the server's may still be on that day, and would show
        // today as "Morgen". Every surface shows a past day as today, so yesterday is today for all of them.
        var yesterday = calendar.Today.AddDays(-1);
        var response = await sync.PushCurrentAsync(async token =>
        {
            await using var db = await dbFactory.CreateDbContextAsync(token);
            var past = await db.Set<TaskItem>().AsNoTracking()
                // Not while the AI may still read the quick entry: moving the day would end that wait.
                .Where(t => t.DeletedAt == null && t.CompletedAt == null && !t.InputPending && t.DueDate != null && t.DueDate < yesterday)
                .ToListAsync(token);
            var day = yesterday.ToString("yyyy-MM-dd", System.Globalization.CultureInfo.InvariantCulture);
            // The task's own time: a real edit made after it (even offline) still wins.
            return past.Select(t => new PushEnvelope(TaskItem.TypeName, t.Id, t.Version, t.ModifiedAt, false, new JsonObject { ["dueDate"] = day })).ToList();
        }, ct);
        return response.Results.Count(r => r.Status == PushStatus.Accepted);
    }
}

internal sealed class TaskReschedulerService(TaskRescheduler rescheduler, TaskCalendar calendar, TimeProvider time, ILogger<TaskReschedulerService> log) : BackgroundService
{
    protected override async Task ExecuteAsync(CancellationToken ct)
    {
        await Task.Delay(TimeSpan.FromSeconds(30), time, ct); // not during short host runs (OpenAPI generation at build time)
        while (!ct.IsCancellationRequested)
        {
            try
            {
                if (await rescheduler.RunAsync(ct) is > 0 and var moved) log.LogInformation("Moved {Count} tasks of old days to yesterday", moved);
            }
            catch (Exception ex) when (!ct.IsCancellationRequested)
            {
                log.LogError(ex, "Moving tasks of past days failed");
            }
            // Shortly after midnight, else in an hour.
            var wait = calendar.UntilTomorrow + TimeSpan.FromSeconds(5);
            await Task.Delay(wait < TimeSpan.FromHours(1) ? wait : TimeSpan.FromHours(1), time, ct);
        }
    }
}
