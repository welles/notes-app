using System.Text.Json.Nodes;
using Notes.Core.Ai;
using Notes.Core.Capture;
using Notes.Core.Contexts;
using Notes.Core.Sync;

namespace Notes.Modules.Tasks;

public sealed class TaskContextSyncHandler() : ContextSyncHandler<TaskContext>(TaskContext.DefaultId)
{
    public override Type DataSchema => typeof(TaskContextData);
}

/// <summary>
/// Last-write-wins (a lost edit of a task is not worth a conflict copy). Icons come from the server: a write on an old
/// copy can neither clear one nor bring back one that was cleared for redrawing, and a new title clears the icon.
/// </summary>
public sealed class TaskItemSyncHandler(TaskCalendar calendar) : SyncHandler<TaskItem>
{
    public override Type DataSchema => typeof(TaskItemData);

    protected override string ScopedContextType => TaskContext.TypeName;

    /// <summary>A task deleted on an old copy must not come back because its icon was drawn meanwhile.</summary>
    public override bool StaleDeleteByLastWrite => true;

    protected override IReadOnlyCollection<string> Fields { get; } = ["title", "description", "priority", "position", "completedAt", "icon", "dueDate", "input", "inputPending", "recurrence", "lastDoneAt", "reminders"];

    protected override string? Invalid(TaskItem e) =>
        e.IconRejected ? "'icon' must be an SVG icon (viewBox 0 0 64 64, basic shapes only, at most 8 KB)."
        : string.IsNullOrWhiteSpace(e.Title) ? "'title' is required." : null;

    protected override void Write(TaskItem e, JsonObject data)
    {
        data["title"] = e.Title;
        data["description"] = e.Description;
        data["priority"] = e.Priority;
        data["position"] = e.Position;
        data["completedAt"] = JsonFields.Value(e.CompletedAt);
        data["icon"] = e.Icon;
        // Only when set: tasks of earlier versions come back as they were (no new null field).
        if (e.DueDate is { } due) data["dueDate"] = due.ToString("yyyy-MM-dd", System.Globalization.CultureInfo.InvariantCulture);
        if (e.Input is not null)
        {
            data["input"] = e.Input;
            data["inputPending"] = e.InputPending;
        }
        if (e.RecurrenceJson is { } recurrence) data["recurrence"] = JsonNode.Parse(recurrence);
        if (e.LastDoneAt is { } done) data["lastDoneAt"] = JsonFields.Value(done);
        if (e.RemindersJson is { } reminders) data["reminders"] = JsonNode.Parse(reminders);
    }

    /// <summary>
    /// A write on the stored version that changes title, priority or day ends the wait for the AI, also from an app of
    /// an earlier version that keeps <c>inputPending</c> as it got it.
    /// </summary>
    protected override Action<TaskItem> Parse(JsonObject data)
    {
        var apply = Parse(data, stored: false);
        var bringsLastDone = data.ContainsKey("lastDoneAt");
        return e =>
        {
            var existed = e.Title.Length > 0;
            var (title, priority, due, completed, recurrence, lastDone) = (e.Title, e.Priority, e.DueDate, e.CompletedAt, e.RecurrenceJson, e.LastDoneAt);
            var reminders = e.RemindersJson;
            apply(e);
            if (existed && e.InputPending && (e.Title != title || e.Priority != priority || e.DueDate != due || !TaskRecurrence.SameJson(e.RecurrenceJson, recurrence)
                || !TaskReminders.SameJson(e.RemindersJson, reminders))) e.InputPending = false;
            if (existed) TickedOffByOldApp(e, (completed, lastDone, due, recurrence), bringsLastDone);
        };
    }

    /// <summary>What is stored was checked when it came in: a later, stricter allowlist must not lock the task.</summary>
    protected override Action<TaskItem> ParseStored(JsonObject data) => Parse(data, stored: true);

    private static Action<TaskItem> Parse(JsonObject data, bool stored)
    {
        var hasTitle = JsonFields.Has(data, "title", out var titleNode);
        var title = hasTitle ? Title(titleNode) : "";
        var hasDescription = JsonFields.Has(data, "description", out var descriptionNode);
        var description = hasDescription ? JsonFields.String(descriptionNode, "description") is { Length: > 0 } d ? d : null : null;
        var hasPriority = JsonFields.Has(data, "priority", out var priorityNode);
        var priority = hasPriority ? Priority(priorityNode) : null;
        var hasPosition = JsonFields.Has(data, "position", out var positionNode);
        var position = hasPosition && positionNode is not null ? JsonFields.Double(positionNode, "position") : 0;
        var hasCompleted = JsonFields.Has(data, "completedAt", out var completedNode);
        var completedAt = hasCompleted ? JsonFields.DateTime(completedNode, "completedAt") : null;
        var hasIcon = JsonFields.Has(data, "icon", out var iconNode);
        var icon = hasIcon ? JsonFields.String(iconNode, "icon") is { Length: > 0 } i ? i : null : null;
        // Stored only in the sanitised form, anything else is refused (Invalid). Apps send the whole task, so the icon
        // they got from here passes unchanged even if the allowlist has become stricter since.
        var cleanIcon = icon is null || stored ? icon : IconSvg.Sanitize(icon);
        var hasDue = JsonFields.Has(data, "dueDate", out var dueNode);
        var due = hasDue ? DueDate(dueNode) : null;
        var hasInput = JsonFields.Has(data, "input", out var inputNode);
        var input = hasInput ? Input(inputNode) : null;
        var hasPending = JsonFields.Has(data, "inputPending", out var pendingNode);
        var pending = hasPending && pendingNode is not null && JsonFields.Bool(pendingNode, "inputPending");
        var hasRecurrence = JsonFields.Has(data, "recurrence", out var recurrenceNode);
        var recurrence = hasRecurrence ? Recurrence(recurrenceNode, stored) : null;
        var hasLastDone = JsonFields.Has(data, "lastDoneAt", out var lastDoneNode);
        var lastDone = hasLastDone ? JsonFields.DateTime(lastDoneNode, "lastDoneAt") : null;
        var hasReminders = JsonFields.Has(data, "reminders", out var remindersNode);
        // What is stored was checked when it came in: a later, stricter limit must not lock the task.
        var reminders = !hasReminders ? null : stored ? (remindersNode is JsonArray { Count: > 0 } r ? r.ToJsonString() : null) : TaskReminders.Check(remindersNode);
        return e =>
        {
            var retitled = hasTitle && e.Title.Length > 0 && title != e.Title;
            if (hasTitle) e.Title = title;
            if (hasDescription) e.Description = description;
            if (hasPriority) e.Priority = priority;
            if (hasPosition) e.Position = position;
            if (hasCompleted) e.CompletedAt = completedAt;
            if (hasDue) e.DueDate = due;
            if (hasInput) e.Input = input;
            if (hasPending) e.InputPending = pending;
            if (hasRecurrence) e.RecurrenceJson = recurrence;
            if (hasLastDone) e.LastDoneAt = lastDone;
            if (hasReminders) e.RemindersJson = reminders;
            if (e.Input is null) e.InputPending = false;
            if (hasIcon && icon != e.Icon)
            {
                if (icon is not null && cleanIcon is null) e.IconRejected = true;
                else e.Icon = cleanIcon;
            }
            // The icon shows the old title: drawn anew (an app sends the whole task, the old icon included).
            else if (retitled) e.Icon = null;
        };
    }

    /// <summary>A write not made on the stored version keeps the stored icon unless it renames the task.</summary>
    protected override Action<TaskItem> ParseStale(JsonObject data)
    {
        var apply = Parse(data, stored: false);
        var bringsLastDone = data.ContainsKey("lastDoneAt");
        return e =>
        {
            if (e.DeletedAt is not null)
            {
                apply(e);
                return;
            }
            var (title, icon, priority, due, input, pending, completed, recurrence) = (e.Title, e.Icon, e.Priority, e.DueDate, e.Input, e.InputPending, e.CompletedAt, e.RecurrenceJson);
            var (lastDone, reminders) = (e.LastDoneAt, e.RemindersJson);
            apply(e);
            e.IconRejected = false; // its icon is dropped anyway: one the allowlist no longer takes must not cost the rest
            // A copy from before the AI read the input (still pending there; a user's change of these fields would have
            // ended that): what the AI made of it stays.
            if (input is not null && !pending && e.InputPending && e.Input == input)
                (e.Title, e.Priority, e.DueDate, e.RecurrenceJson, e.RemindersJson, e.InputPending) = (title, priority, due, recurrence, reminders, false);
            // After that: an old copy ticked off moves on from what the AI read.
            TickedOffByOldApp(e, (completed, lastDone, due, recurrence), bringsLastDone);
            e.Icon = e.Title == title ? icon : null;
        };
    }

    /// <summary>
    /// An app that does not know recurrences ticks a recurring task off by setting <c>completedAt</c> (keeping <c>recurrence</c>
    /// and <c>lastDoneAt</c> as it got them): it moves to its next day instead. Finishing for good sets <c>lastDoneAt</c> to
    /// <c>completedAt</c>; a rule that ends or is not understood is finished anyway.
    /// </summary>
    private void TickedOffByOldApp(TaskItem e, (DateTime? Completed, DateTime? LastDone, DateOnly? Due, string? Recurrence) before, bool bringsLastDone)
    {
        if (before.Completed is not null || e.CompletedAt is not { } done || e.Recurrence is null) return;
        // Finished for good: the write itself brings lastDoneAt equal to completedAt.
        if (bringsLastDone && e.LastDoneAt == done) return;
        // The same tick once more (an older app sends its copy again before it pulled the move): already moved on.
        if (before.LastDone == done)
        {
            (e.CompletedAt, e.LastDoneAt, e.DueDate, e.RecurrenceJson) = (null, done, before.Due, before.Recurrence);
            return;
        }
        if (e.Recurrence is not { } recurrence || recurrence.Next(e.DueDate, calendar.DayOf(done)) is not { } next) return;
        e.CompletedAt = null;
        e.DueDate = next;
        e.LastDoneAt = done;
        e.InputPending = false; // the AI must not move it back to the day just done
        if (recurrence.Remaining is { } n) e.RecurrenceJson = (recurrence with { Remaining = n - 1 }).ToJson(JsonNode.Parse(e.RecurrenceJson!)!.AsObject()).ToJsonString();
    }

    /// <summary>"Umwandeln in …" from a task: the title becomes the heading, the description the text.</summary>
    protected override CaptureContent Export(TaskItem e) => new(e.Title, e.Description ?? "");

    private static string Title(JsonNode? node)
    {
        var title = JsonFields.String(node, "title")?.Trim();
        if (string.IsNullOrEmpty(title)) throw new SyncDataException("'title' must not be empty.");
        if (title.Length > TaskItem.MaxTitleLength) throw new SyncDataException($"'title' must be at most {TaskItem.MaxTitleLength} characters.");
        return title;
    }

    private static string? Input(JsonNode? node)
    {
        var input = JsonFields.String(node, "input");
        if (input is { Length: > TaskItem.MaxInputLength }) throw new SyncDataException($"'input' must be at most {TaskItem.MaxInputLength} characters.");
        return string.IsNullOrWhiteSpace(input) ? null : input;
    }

    /// <summary>
    /// Null or <c>{ rule, from, start, remaining?, input? }</c> (<see cref="TaskRecurrence"/>), as JSON with unknown fields. A
    /// rule of another version is kept as it is if it is <c>KEY=VALUE;…</c>; one this version understands is normalised.
    /// </summary>
    private static string? Recurrence(JsonNode? node, bool stored)
    {
        if (node is null) return null;
        if (node is not JsonObject o) throw new SyncDataException("'recurrence' must be null or an object.");
        var rule = JsonFields.String(o["rule"], "recurrence.rule");
        if (!RecurrenceRule.IsWellFormed(rule)) throw new SyncDataException("'recurrence.rule' must be an RRULE (KEY=VALUE;…, at most 500 characters).");
        if (JsonFields.String(o["from"], "recurrence.from") is not { Length: > 0 and <= 20 }) throw new SyncDataException("'recurrence.from' must be \"due\" or \"done\".");
        if (!DateOnly.TryParseExact(JsonFields.String(o["start"], "recurrence.start"), "yyyy-MM-dd", System.Globalization.CultureInfo.InvariantCulture, System.Globalization.DateTimeStyles.None, out _))
            throw new SyncDataException("'recurrence.start' must be a day as yyyy-MM-dd.");
        if (o["remaining"] is { } remaining && JsonFields.Double(remaining, "recurrence.remaining") is var n && (n < 1 || n > 9999 || n != Math.Floor(n)))
            throw new SyncDataException("'recurrence.remaining' must be left out or a whole number from 1 to 9999.");
        if (o["input"] is { } input && JsonFields.String(input, "recurrence.input") is { Length: > TaskRecurrence.MaxInputLength })
            throw new SyncDataException($"'recurrence.input' must be at most {TaskRecurrence.MaxInputLength} characters.");
        var copy = o.DeepClone().AsObject();
        // As a plain whole number (5.0 or 1e1 pass the check above but would not read back as one).
        if (o["remaining"] is { } left) copy["remaining"] = (int)JsonFields.Double(left, "recurrence.remaining");
        if (!stored && RecurrenceRule.Parse(rule) is { } understood) copy["rule"] = understood.ToString();
        return copy.ToJsonString();
    }

    /// <summary>Null or a day as <c>yyyy-MM-dd</c>; past days are taken (an app that was offline), they count as today.</summary>
    private static DateOnly? DueDate(JsonNode? node)
    {
        if (node is null) return null;
        var text = JsonFields.String(node, "dueDate");
        return DateOnly.TryParseExact(text, "yyyy-MM-dd", System.Globalization.CultureInfo.InvariantCulture, System.Globalization.DateTimeStyles.None, out var day)
            ? day
            : throw new SyncDataException("'dueDate' must be null or a day as yyyy-MM-dd.");
    }

    /// <summary>Null or a whole number ≥ 1: 1–3 are known, higher ones (a newer version's) are kept.</summary>
    private static int? Priority(JsonNode? node)
    {
        if (node is null) return null;
        var value = JsonFields.Double(node, "priority");
        return value is >= 1 and <= int.MaxValue && value == Math.Floor(value) ? (int)value : throw new SyncDataException("'priority' must be null or a whole number ≥ 1.");
    }
}
