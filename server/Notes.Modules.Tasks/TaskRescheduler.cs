using System.Text.Json.Nodes;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;
using Notes.Core.Data;
using Notes.Core.Sync;

namespace Notes.Modules.Tasks;

/// <summary>
/// No task stays planned for a past day: open tasks of past days are moved to today, right after midnight and every
/// hour (a day that came in from an app that was offline).
/// </summary>
public sealed class TaskRescheduler(IDbContextFactory<NotesDbContext> dbFactory, SyncService sync, TaskCalendar calendar)
{
    /// <summary>One pass. Returns how many tasks were moved.</summary>
    public async Task<int> RunAsync(CancellationToken ct = default)
    {
        var today = calendar.Today;
        var response = await sync.PushCurrentAsync(async token =>
        {
            await using var db = await dbFactory.CreateDbContextAsync(token);
            var past = await db.Set<TaskItem>().AsNoTracking()
                .Where(t => t.DeletedAt == null && t.CompletedAt == null && t.DueDate != null && t.DueDate < today)
                .ToListAsync(token);
            var day = today.ToString("yyyy-MM-dd", System.Globalization.CultureInfo.InvariantCulture);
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
                if (await rescheduler.RunAsync(ct) is > 0 and var moved) log.LogInformation("Moved {Count} tasks of past days to today", moved);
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
