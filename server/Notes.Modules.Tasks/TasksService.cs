using System.Text.Json.Nodes;
using Microsoft.EntityFrameworkCore;
using Notes.Core.Data;
using Notes.Core.Sync;

namespace Notes.Modules.Tasks;

/// <summary>
/// What the task dialog saves. The recurrence only when <paramref name="RecurrenceEdited"/> (null = none); it needs a day.
/// The reminders as the dialog shows them (null = not shown, left as they are).
/// </summary>
public sealed record TaskEdit(string Title, string? Description, int? Priority, DateOnly? DueDate, TaskRecurrence? Recurrence = null, bool RecurrenceEdited = false,
    IReadOnlyList<TaskReminder>? Reminders = null);

/// <summary>A task ticked off (<see cref="TasksService.CompleteAsync"/>): the day a recurring one moved to (null = done), and what it was before, for undo.</summary>
public sealed record TaskTick(Guid Id, DateOnly? Next, DateOnly? PreviousDue, DateTime? PreviousLastDone, string? PreviousRecurrence);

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
    public async Task<Guid> CaptureAsync(Guid contextId, string input, DateOnly? dueDate = null, CancellationToken ct = default)
    {
        var text = input.Trim();
        if (text.Length > TaskItem.MaxInputLength) text = text[..TaskItem.MaxInputLength];
        var parsed = TaskInput.Parse(text, calendar.Today, now: TimeOnly.FromDateTime(calendar.Now), places: await PlaceNamesAsync(ct));
        var title = parsed.Title.Length > TaskItem.MaxTitleLength ? parsed.Title[..TaskItem.MaxTitleLength] : parsed.Title;
        return await CreateAsync(contextId, title, parsed.Priority, dueDate: parsed.DueDate ?? dueDate, input: text, recurrence: parsed.Recurrence, reminders: parsed.Reminders, ct: ct);
    }

    /// <summary>A new open task at the end of the context's list.</summary>
    public async Task<Guid> CreateAsync(Guid contextId, string title, int? priority = null, string? description = null, DateOnly? dueDate = null,
        string? input = null, TaskRecurrence? recurrence = null, IReadOnlyList<TaskReminder>? reminders = null, CancellationToken ct = default)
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
            ["recurrence"] = recurrence?.ToJson(),
            ["reminders"] = TaskReminders.ToJson(reminders ?? []),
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
        // A recurrence needs a day: without one it goes too.
        if (edit.DueDate is null && shown.RecurrenceJson is not null) data["recurrence"] = null;
        else if (edit.RecurrenceEdited && edit.DueDate is not null && edit.Recurrence != shown.Recurrence)
            data["recurrence"] = edit.Recurrence?.ToJson(Object(shown.RecurrenceJson));
        // Only when they differ from what the dialog was opened with: a reminder set elsewhere meanwhile stays.
        if (edit.Reminders is { } reminders && !shown.Reminders.SequenceEqual(reminders))
            data["reminders"] = TaskReminders.ToJson(reminders, shown.RemindersJson);
        await PushAsync(shown.Id, data, ct);
    }

    public Task SetPriorityAsync(Guid id, int? priority, CancellationToken ct = default) =>
        PushAsync(id, new JsonObject { ["priority"] = priority }, ct);

    /// <summary>
    /// Ticks off open tasks (completed ones keep their time), in one push. A recurring one moves to its next day instead
    /// (<see cref="TaskRecurrence.Next"/>); one whose recurrence ends (or is not understood) is finished for good.
    /// </summary>
    public async Task<IReadOnlyList<TaskTick>> CompleteAsync(IReadOnlyCollection<Guid> ids, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var open = await db.Set<TaskItem>().AsNoTracking().Where(t => ids.Contains(t.Id) && t.DeletedAt == null && t.CompletedAt == null).ToListAsync(ct);
        if (open.Count == 0) return [];
        var now = SyncTime.Now(time);
        var today = calendar.Today;
        var ticks = new List<TaskTick>();
        var entries = new List<PushEnvelope>();
        foreach (var t in open)
        {
            var data = new JsonObject();
            DateOnly? next = null;
            if (t.Recurrence is { } recurrence && recurrence.Next(t.DueDate, today) is { } day)
            {
                next = day;
                data["dueDate"] = Day(day);
                if (recurrence.Remaining is { } n) data["recurrence"] = (recurrence with { Remaining = n - 1 }).ToJson(Object(t.RecurrenceJson));
            }
            else data["completedAt"] = JsonFields.Value(now);
            // Finishing for good is told apart from an older app's tick by this (TaskItemSyncHandler).
            if (t.RecurrenceJson is not null) data["lastDoneAt"] = JsonFields.Value(now);
            if (t.InputPending && data.ContainsKey("dueDate")) data["inputPending"] = false;
            entries.Add(new PushEnvelope(TaskItem.TypeName, t.Id, t.Version, now, false, data));
            ticks.Add(new TaskTick(t.Id, next, t.DueDate, t.LastDoneAt, t.RecurrenceJson));
        }
        await sync.PushAsync(entries, PushOrigin.Local, ct: ct);
        return ticks;
    }

    /// <summary>Undoes moving a recurring task on (<see cref="CompleteAsync"/>): its day, last done and times left as they were.</summary>
    public async Task UndoTickAsync(TaskTick tick, CancellationToken ct = default)
    {
        // Only while it is still where this tick put it: a later tick (or edit) is not undone with it.
        if (tick.Next is null || await GetAsync(tick.Id, ct) is not { DeletedAt: null, CompletedAt: null } task || task.DueDate != tick.Next) return;
        var data = new JsonObject { ["dueDate"] = Day(tick.PreviousDue), ["lastDoneAt"] = JsonFields.Value(tick.PreviousLastDone) };
        if (task.RecurrenceJson != tick.PreviousRecurrence) data["recurrence"] = Object(tick.PreviousRecurrence);
        await PushAsync(tick.Id, data, ct);
    }

    /// <summary>"Endgültig erledigen": a recurring task is done for good and goes to the done list.</summary>
    public async Task FinishAsync(Guid id, CancellationToken ct = default)
    {
        if (await GetAsync(id, ct) is not { DeletedAt: null, CompletedAt: null } task) return;
        var now = SyncTime.Now(time);
        var data = new JsonObject { ["completedAt"] = JsonFields.Value(now) };
        if (task.RecurrenceJson is not null) data["lastDoneAt"] = JsonFields.Value(now);
        await PushAsync(id, data, ct);
    }

    /// <summary>Undoes finishing a recurring task (or its last tick): open again, last done as it was before.</summary>
    public async Task UndoFinishAsync(Guid id, DateTime? previousLastDone, CancellationToken ct = default)
    {
        if (await GetAsync(id, ct) is not { DeletedAt: null, CompletedAt: not null }) return;
        await PushAsync(id, new JsonObject { ["completedAt"] = null, ["lastDoneAt"] = JsonFields.Value(previousLastDone) }, ct);
    }

    /// <summary>"Diesen Termin überspringen": to the next day without counting as done. False when there is none.</summary>
    public async Task<bool> SkipAsync(Guid id, CancellationToken ct = default)
    {
        if (await GetAsync(id, ct) is not { DeletedAt: null, CompletedAt: null, Recurrence: { } recurrence } task
            || recurrence.NextSkipping(task.DueDate, calendar.Today) is not { } next) return false;
        await PushAsync(id, new JsonObject { ["dueDate"] = Day(next) }, ct);
        return true;
    }

    /// <summary>
    /// Sets or removes (null) the recurrence. A task without a day gets the rule's first one; unknown fields of the
    /// recurrence it had stay.
    /// </summary>
    public async Task SetRecurrenceAsync(Guid id, TaskRecurrence? recurrence, CancellationToken ct = default)
    {
        if (await GetAsync(id, ct) is not { DeletedAt: null } task) return;
        var data = new JsonObject { ["recurrence"] = recurrence?.ToJson(Object(task.RecurrenceJson)) };
        if (recurrence is not null && task.DueDate is null && recurrence.First() is { } first) data["dueDate"] = Day(first);
        await PushAsync(id, data, ct);
    }

    private static JsonObject? Object(string? json) => json is null ? null : JsonNode.Parse(json)!.AsObject();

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

    /// <summary>The places the quick entry can name (not deleted).</summary>
    public async Task<IReadOnlyList<PlaceName>> PlaceNamesAsync(CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        return await db.Set<TaskPlace>().AsNoTracking().Where(p => p.DeletedAt == null).OrderBy(p => p.Position).Select(p => new PlaceName(p.Id, p.Name)).ToListAsync(ct);
    }

    private static string? Day(DateOnly? day) => day?.ToString("yyyy-MM-dd", System.Globalization.CultureInfo.InvariantCulture);

    private static IQueryable<TaskItem> Open(NotesDbContext db, Guid contextId) =>
        db.Set<TaskItem>().Where(t => t.ContextId == contextId && t.DeletedAt == null && t.CompletedAt == null);

    internal static async Task<double> EndPositionAsync(NotesDbContext db, Guid contextId, CancellationToken ct) =>
        (await Open(db, contextId).MaxAsync(t => (double?)t.Position, ct) ?? -1) + 1;

    /// <summary>A change on the stored version (last write wins); nothing to send, nothing sent.</summary>
    private async Task PushAsync(Guid id, JsonObject data, CancellationToken ct)
    {
        if (data.Count == 0 || await GetAsync(id, ct) is not { DeletedAt: null } task) return;
        // The user decided these: the AI must not change them any more.
        if (task.InputPending && (data.ContainsKey("title") || data.ContainsKey("priority") || data.ContainsKey("dueDate") || data.ContainsKey("recurrence") || data.ContainsKey("reminders"))) data["inputPending"] = false;
        await sync.PushAsync([new PushEnvelope(TaskItem.TypeName, id, task.Version, SyncTime.Now(time), false, data)], PushOrigin.Local, ct: ct);
    }
}
