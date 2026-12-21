using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;
using Notes.Core.Data;
using Notes.Core.Sync;
using Notes.Core.Trash;

namespace Notes.Modules.Checklists;

/// <summary>
/// Deleting a template or closing a run leaves its sections and points as they are, so it comes back whole from the trash.
/// Once it has left the trash (<see cref="TrashService.Retention"/>), or is gone for good, they are deleted too.
/// </summary>
public sealed class ChecklistCleanup(IDbContextFactory<NotesDbContext> dbFactory, SyncService sync, TimeProvider time)
{
    /// <summary>At most this many deletions per push, so the write lock is never held for long.</summary>
    internal const int Batch = 500;

    /// <summary>Deletes sections and points whose template or run left the trash. Returns how many.</summary>
    public async Task<int> RunAsync(CancellationToken ct = default)
    {
        var total = 0;
        while (!ct.IsCancellationRequested)
        {
            var count = 0;
            await sync.PushCurrentAsync(async c =>
            {
                await using var db = await dbFactory.CreateDbContextAsync(c);
                var now = SyncTime.Now(time);
                var cutoff = now - TrashService.Retention;
                // Parents still in use: living, or deleted and still in the trash.
                var templates = db.Set<ChecklistTemplate>().Where(t => t.DeletedAt == null || t.DeletedAt >= cutoff).Select(t => (Guid?)t.Id);
                var runs = db.Set<ChecklistRun>().Where(r => r.DeletedAt == null || r.DeletedAt >= cutoff).Select(r => (Guid?)r.Id);
                var sections = await db.Set<ChecklistSection>().AsNoTracking()
                    .Where(s => s.DeletedAt == null && !templates.Contains(s.TemplateId) && !runs.Contains(s.RunId))
                    .Take(Batch).ToListAsync(c);
                var items = await db.Set<ChecklistItem>().AsNoTracking()
                    .Where(i => i.DeletedAt == null && !templates.Contains(i.TemplateId) && !runs.Contains(i.RunId))
                    .Take(Batch - sections.Count).ToListAsync(c);
                count = sections.Count + items.Count;
                return [.. items.Select(i => new PushEnvelope(ChecklistItem.TypeName, i.Id, i.Version, now, true, null)),
                    .. sections.Select(s => new PushEnvelope(ChecklistSection.TypeName, s.Id, s.Version, now, true, null))];
            }, ct);
            total += count;
            if (count < Batch) break;
        }
        return total;
    }
}

internal sealed class ChecklistCleanupService(ChecklistCleanup cleanup, TimeProvider time, ILogger<ChecklistCleanupService> log) : BackgroundService
{
    protected override async Task ExecuteAsync(CancellationToken ct)
    {
        await Task.Delay(TimeSpan.FromMinutes(1), time, ct); // not during short host runs (OpenAPI generation at build time)
        while (!ct.IsCancellationRequested)
        {
            try
            {
                if (await cleanup.RunAsync(ct) is > 0 and var deleted) log.LogInformation("Deleted {Count} sections and points of checklists that left the trash", deleted);
            }
            catch (Exception ex) when (!ct.IsCancellationRequested)
            {
                log.LogError(ex, "Cleaning up checklists failed");
            }
            await Task.Delay(TimeSpan.FromHours(6), time, ct);
        }
    }
}
