using System.Text.Json.Nodes;
using Microsoft.EntityFrameworkCore;
using Notes.Core.Data;
using Notes.Core.Sync;

namespace Notes.Modules.Tasks;

/// <summary>What the task dialog saves.</summary>
public sealed record TaskEdit(string Title, string? Description, int? Priority, DateOnly? DueDate);

/// <summary>
/// Task operations for the web UI. Every write is a push through <see cref="SyncService"/> (same rules as the apps), on
/// the stored version: last write wins, and what the user did not change is not sent.
/// </summary>
public sealed class TasksService(IDbContextFactory<NotesDbContext> dbFactory, SyncService sync, TimeProvider time, TaskCalendar calendar)
{
    /// <summary>A task ticked off stays on screen this long (struck through, can be unticked), then it leaves the list.</summary>
    public static readonly TimeSpan CompletedLinger = TimeSpan.FromSeconds(1);

    private const double MinGap = 1e-6;

    /// <summary>Open tasks of a context in manual order.</summary>
    public async Task<IReadOnlyList<TaskItem>> ListOpenAsync(Guid contextId, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        return await Open(db, contextId).OrderBy(t => t.Position).ThenBy(t => t.CreatedAt).AsNoTracking().ToListAsync(ct);
    }

    /// <summary>Completed tasks of a context, most recently completed first.</summary>
    public async Task<IReadOnlyList<TaskItem>> ListCompletedAsync(Guid contextId, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        return await db.Set<TaskItem>().AsNoTracking()
            .Where(t => t.ContextId == contextId && t.DeletedAt == null && t.CompletedAt != null)
            .OrderByDescending(t => t.CompletedAt).ThenByDescending(t => t.CreatedAt).ToListAsync(ct);
    }

    public async Task<TaskItem?> GetAsync(Guid id, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        return await db.Set<TaskItem>().AsNoTracking().FirstOrDefaultAsync(t => t.Id == id, ct);
    }

    /// <summary>
    /// A task from the quick entry (<see cref="TaskInput"/>): title, priority and day as recognised, the input kept for
    /// the AI (<see cref="TaskInputReader"/>). Without a day in it, <paramref name="dueDate"/>.
    /// </summary>
    public Task<Guid> CaptureAsync(Guid contextId, string input, DateOnly? dueDate = null, CancellationToken ct = default)
    {
        var text = input.Trim();
        if (text.Length > TaskItem.MaxInputLength) text = text[..TaskItem.MaxInputLength];
        var parsed = TaskInput.Parse(text, calendar.Today);
        var title = parsed.Title.Length > TaskItem.MaxTitleLength ? parsed.Title[..TaskItem.MaxTitleLength] : parsed.Title;
        return CreateAsync(contextId, title, parsed.Priority, dueDate: parsed.DueDate ?? dueDate, input: text, ct: ct);
    }

    /// <summary>A new open task at the end of the context's list.</summary>
    public async Task<Guid> CreateAsync(Guid contextId, string title, int? priority = null, string? description = null, DateOnly? dueDate = null,
        string? input = null, CancellationToken ct = default)
    {
        var clean = title.Trim();
        if (clean.Length == 0) throw new ArgumentException("Title is empty.", nameof(title));
        double position;
        await using (var db = await dbFactory.CreateDbContextAsync(ct))
            position = await EndPositionAsync(db, contextId, ct);
        var id = Guid.CreateVersion7();
        var now = SyncTime.Now(time);
        await sync.PushAsync([new PushEnvelope(TaskItem.TypeName, id, null, now, false, new JsonObject
        {
            ["createdAt"] = JsonFields.Value(now),
            ["contextId"] = contextId.ToString(),
            ["title"] = clean,
            ["description"] = string.IsNullOrWhiteSpace(description) ? null : description,
            ["priority"] = priority,
            ["position"] = position,
            ["completedAt"] = null,
            ["icon"] = null,
            ["dueDate"] = Day(dueDate),
            ["input"] = input,
            ["inputPending"] = input is not null,
        })], PushOrigin.Local, atomic: true, ct);
        return id;
    }

    /// <summary>
    /// Saves the dialog: only what differs from what it showed (<paramref name="shown"/>). A new title clears the icon
    /// (the sync handler does that), so it is drawn anew.
    /// </summary>
    public async Task UpdateAsync(TaskItem shown, TaskEdit edit, CancellationToken ct = default)
    {
        var data = new JsonObject();
        var title = edit.Title.Trim();
        if (title.Length > 0 && title != shown.Title) data["title"] = title;
        var description = string.IsNullOrWhiteSpace(edit.Description) ? null : edit.Description;
        if (description != shown.Description) data["description"] = description;
        // An unknown priority (shown as none) stays unless another one was picked.
        if (edit.Priority != TaskPriorities.Known(shown.Priority)) data["priority"] = edit.Priority;
        // The dialog shows a past day as today: saving it unchanged keeps the stored day (another device may still be on it).
        if (edit.DueDate != calendar.Effective(shown.DueDate)) data["dueDate"] = Day(edit.DueDate);
        await PushAsync(shown.Id, data, ct);
    }

    public Task SetPriorityAsync(Guid id, int? priority, CancellationToken ct = default) =>
        PushAsync(id, new JsonObject { ["priority"] = priority }, ct);

    /// <summary>Ticks off open tasks (completed ones keep their time), in one push.</summary>
    public async Task CompleteAsync(IReadOnlyCollection<Guid> ids, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var open = await db.Set<TaskItem>().AsNoTracking().Where(t => ids.Contains(t.Id) && t.DeletedAt == null && t.CompletedAt == null).ToListAsync(ct);
        if (open.Count == 0) return;
        var now = SyncTime.Now(time);
        await sync.PushAsync(open.Select(t => new PushEnvelope(TaskItem.TypeName, t.Id, t.Version, now, false,
            new JsonObject { ["completedAt"] = JsonFields.Value(now) })).ToList(), PushOrigin.Local, ct: ct);
    }

    /// <summary>Open again, at its old place in the list.</summary>
    public async Task UncompleteAsync(Guid id, CancellationToken ct = default)
    {
        if (await GetAsync(id, ct) is not { DeletedAt: null, CompletedAt: not null }) return;
        await PushAsync(id, new JsonObject { ["completedAt"] = null }, ct);
    }

    /// <summary>Tombstone (undo with <see cref="RestoreAsync"/>).</summary>
    public async Task<bool> DeleteAsync(Guid id, CancellationToken ct = default)
    {
        if (await GetAsync(id, ct) is not { DeletedAt: null } task) return false;
        var result = await sync.PushAsync([new PushEnvelope(TaskItem.TypeName, id, task.Version, SyncTime.Now(time), true, null)], PushOrigin.Local, ct: ct);
        return result.Results[0].Status == PushStatus.Accepted;
    }

    public async Task RestoreAsync(Guid id, CancellationToken ct = default)
    {
        if (await GetAsync(id, ct) is not { DeletedAt: not null } task) return;
        await sync.PushAsync([new PushEnvelope(TaskItem.TypeName, id, task.Version, SyncTime.Now(time), false, [])], PushOrigin.Local, ct: ct);
    }

    /// <summary>"Icon neu zeichnen": the task forgets its icon, the painter draws a new one.</summary>
    public async Task ClearIconAsync(Guid id, CancellationToken ct = default)
    {
        if (await GetAsync(id, ct) is not { DeletedAt: null, Icon: not null }) return;
        await PushAsync(id, new JsonObject { ["icon"] = null }, ct);
    }

    /// <summary>Moves a task into another tasks context, at the end of its list.</summary>
    public async Task MoveAsync(Guid id, Guid contextId, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        if (await db.Set<TaskItem>().AsNoTracking().FirstOrDefaultAsync(t => t.Id == id && t.DeletedAt == null, ct) is not { } task
            || task.ContextId == contextId) return;
        var position = await EndPositionAsync(db, contextId, ct);
        // Atomic: a context that is not a tasks.context is refused with an exception.
        await sync.PushAsync([new PushEnvelope(TaskItem.TypeName, id, task.Version, SyncTime.Now(time), false,
            new JsonObject { ["contextId"] = contextId.ToString(), ["position"] = position })], PushOrigin.Local, atomic: true, ct);
    }

    /// <summary>
    /// Places an open task between two neighbours of its list (either may be null at the start/end). Renormalises all
    /// positions of the context's open tasks when the gap becomes too small – one push either way.
    /// </summary>
    public async Task ReorderAsync(Guid id, Guid? after, Guid? before, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var task = await db.Set<TaskItem>().AsNoTracking().FirstOrDefaultAsync(t => t.Id == id, ct)
            ?? throw new InvalidOperationException("Task does not exist.");
        var list = await Open(db, task.ContextId).Where(t => t.Id != id).OrderBy(t => t.Position).ThenBy(t => t.CreatedAt).AsNoTracking().ToListAsync(ct);
        var a = after is null ? null : list.FirstOrDefault(t => t.Id == after);
        var b = before is null ? null : list.FirstOrDefault(t => t.Id == before);
        var now = SyncTime.Now(time);

        if (a is not null && b is not null && Math.Abs(b.Position - a.Position) < MinGap)
        {
            list.Insert(list.IndexOf(a) + 1, task);
            var entries = list.Select((t, i) => (t, pos: (double)i))
                .Where(x => x.t.Position != x.pos || x.t.Id == id)
                .Select(x => new PushEnvelope(TaskItem.TypeName, x.t.Id, x.t.Version, now, false, new JsonObject { ["position"] = x.pos }))
                .ToList();
            await sync.PushAsync(entries, PushOrigin.Local, ct: ct);
            return;
        }

        double position = (a, b) switch
        {
            (null, null) => task.Position,
            ({ } x, null) => x.Position + 1,
            (null, { } y) => y.Position - 1,
            ({ } x, { } y) => (x.Position + y.Position) / 2,
        };
        if (position == task.Position) return;
        await sync.PushAsync([new PushEnvelope(TaskItem.TypeName, id, task.Version, now, false, new JsonObject { ["position"] = position })], PushOrigin.Local, ct: ct);
    }

    private static string? Day(DateOnly? day) => day?.ToString("yyyy-MM-dd", System.Globalization.CultureInfo.InvariantCulture);

    private static IQueryable<TaskItem> Open(NotesDbContext db, Guid contextId) =>
        db.Set<TaskItem>().Where(t => t.ContextId == contextId && t.DeletedAt == null && t.CompletedAt == null);

    private static async Task<double> EndPositionAsync(NotesDbContext db, Guid contextId, CancellationToken ct) =>
        (await Open(db, contextId).MaxAsync(t => (double?)t.Position, ct) ?? -1) + 1;

    /// <summary>A change on the stored version (last write wins); nothing to send, nothing sent.</summary>
    private async Task PushAsync(Guid id, JsonObject data, CancellationToken ct)
    {
        if (data.Count == 0 || await GetAsync(id, ct) is not { DeletedAt: null } task) return;
        // The user decided these: the AI must not change them any more.
        if (task.InputPending && (data.ContainsKey("title") || data.ContainsKey("priority") || data.ContainsKey("dueDate"))) data["inputPending"] = false;
        await sync.PushAsync([new PushEnvelope(TaskItem.TypeName, id, task.Version, SyncTime.Now(time), false, data)], PushOrigin.Local, ct: ct);
    }
}
