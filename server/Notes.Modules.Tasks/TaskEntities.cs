using System.ComponentModel;
using System.ComponentModel.DataAnnotations.Schema;
using System.Text.Json.Nodes;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Metadata.Builders;
using Notes.Core.Ai;
using Notes.Core.Contexts;
using Notes.Core.Sync;

namespace Notes.Modules.Tasks;

/// <summary>
/// A context of the tasks module ("Privat", "Arbeit", …), separate from the shared <c>core.context</c>. Entity type
/// <c>tasks.context</c>.
/// </summary>
[SyncEntityType(TypeName)]
public sealed class TaskContext : ContextEntity
{
    public const string TypeName = "tasks.context";

    /// <summary>Fixed, well-known id of the default context "Privat". Clients know it too, so offline first starts never create duplicates.</summary>
    public static readonly Guid DefaultId = Guid.Parse("019a0000-0000-7000-8000-000000000101");
}

/// <summary>A task. Entity type <c>tasks.task</c>, in a <see cref="TaskContext"/>.</summary>
[SyncEntityType(TypeName)]
public sealed class TaskItem : ContextScopedEntity
{
    public const string TypeName = "tasks.task";

    public const int MaxTitleLength = 500;

    public const int MaxInputLength = 1000;

    /// <summary>Trimmed, never empty, at most <see cref="MaxTitleLength"/> characters.</summary>
    public string Title { get; set; } = "";

    /// <summary>Basic Markdown (<see cref="Notes.Core.Web.Markdown"/>), null = none.</summary>
    public string? Description { get; set; }

    /// <summary>1 (highest) to 3, null = none. Other whole numbers (from newer versions) are kept and shown as none.</summary>
    public int? Priority { get; set; }

    /// <summary>Manual order within the context (ascending).</summary>
    public double Position { get; set; }

    /// <summary>When it was done; null = open.</summary>
    public DateTime? CompletedAt { get; set; }

    /// <summary>
    /// The day it is planned for, null = none. A past day counts as today (<see cref="TaskCalendar.Effective"/>);
    /// <see cref="TaskRescheduler"/> moves open tasks of days before yesterday to yesterday.
    /// </summary>
    public DateOnly? DueDate { get; set; }

    /// <summary>Drawn by the AI from the title (<see cref="TaskIconPainter"/>), sanitised SVG (<see cref="IconSvg"/>); null = none (yet).</summary>
    public string? Icon { get; set; }

    /// <summary>What was typed into the quick entry (<see cref="TaskInput"/>), as typed; null = made otherwise.</summary>
    public string? Input { get; set; }

    /// <summary>
    /// <see cref="Input"/> still waits for the AI (<see cref="TaskInputReader"/>); cleared by it, or by the user changing
    /// title, priority or day first.
    /// </summary>
    public bool InputPending { get; set; }

    /// <summary>
    /// <c>recurrence</c> as JSON (<see cref="TaskRecurrence"/>, unknown fields of newer versions included); null = none. Ticking
    /// off moves the task to its next day; only finishing it for good sets <see cref="CompletedAt"/>.
    /// </summary>
    public string? RecurrenceJson { get; set; }

    /// <summary>The recurrence, if it has one of a shape this version reads.</summary>
    [NotMapped]
    public TaskRecurrence? Recurrence => TaskRecurrence.FromJson(RecurrenceJson);

    /// <summary>When a recurring task was last ticked off (also when it was finished for good); null = never.</summary>
    public DateTime? LastDoneAt { get; set; }

    /// <summary><c>reminders</c> as JSON (<see cref="TaskReminders"/>, unknown types and fields included); null = none.</summary>
    public string? RemindersJson { get; set; }

    /// <summary>The reminders this version understands.</summary>
    [NotMapped]
    public IReadOnlyList<TaskReminder> Reminders => TaskReminders.Read(RemindersJson);

    /// <summary>A write brought an icon that is not allowed (checked in <see cref="TaskItemSyncHandler"/>, not stored).</summary>
    [NotMapped]
    internal bool IconRejected { get; set; }
}

public static class TaskPriorities
{
    /// <summary>The priorities this version knows, highest first.</summary>
    public static readonly IReadOnlyList<int> All = [1, 2, 3];

    /// <summary>A priority this version knows, else null (none, also for unknown values).</summary>
    public static int? Known(int? priority) => priority is { } p && All.Contains(p) ? p : null;

    public static string Label(int? priority) => Known(priority) is { } p ? $"Priorität {p}" : "Ohne Priorität";

    /// <summary>Short label for chips.</summary>
    public static string Short(int? priority) => Known(priority) is { } p ? $"P{p}" : "Keine";

    /// <summary>CSS class carrying the priority colour (red, yellow, blue, grey).</summary>
    public static string CssClass(int? priority) => Known(priority) is { } p ? $"tasks-p{p}" : "tasks-p0";
}

/// <summary>Days as the user lives them: in the server's time zone (<c>Notes:TimeZone</c>, default Europe/Berlin).</summary>
public sealed class TaskCalendar(TimeProvider time, TimeZoneInfo zone)
{
    public const string DefaultZone = "Europe/Berlin";

    public TaskCalendar(TimeProvider time, Microsoft.Extensions.Configuration.IConfiguration? config = null)
        : this(time, TimeZoneInfo.FindSystemTimeZoneById(config?["Notes:TimeZone"] is { Length: > 0 } z ? z : DefaultZone)) { }

    public DateOnly Today => DateOnly.FromDateTime(TimeZoneInfo.ConvertTime(time.GetUtcNow(), zone).DateTime);

    /// <summary>Wall-clock time here, to the minute (reminders are wall-clock times).</summary>
    public DateTime Now
    {
        get
        {
            var now = TimeZoneInfo.ConvertTime(time.GetUtcNow(), zone).DateTime;
            return new DateTime(now.Year, now.Month, now.Day, now.Hour, now.Minute, 0, DateTimeKind.Unspecified);
        }
    }

    /// <summary>The day a moment (UTC) falls on here.</summary>
    public DateOnly DayOf(DateTime utc) =>
        DateOnly.FromDateTime(TimeZoneInfo.ConvertTimeFromUtc(DateTime.SpecifyKind(utc, DateTimeKind.Utc), zone));

    /// <summary>The wall-clock time of a moment (UTC) here, to the minute.</summary>
    public TimeOnly TimeOf(DateTime utc)
    {
        var local = TimeZoneInfo.ConvertTimeFromUtc(DateTime.SpecifyKind(utc, DateTimeKind.Utc), zone);
        return new TimeOnly(local.Hour, local.Minute);
    }

    /// <summary>The time left until the next day starts.</summary>
    public TimeSpan UntilTomorrow
    {
        get
        {
            var now = TimeZoneInfo.ConvertTime(time.GetUtcNow(), zone);
            var midnight = new DateTimeOffset(now.Date.AddDays(1), zone.GetUtcOffset(now.Date.AddDays(1)));
            return midnight - now;
        }
    }

    /// <summary>
    /// Calls <paramref name="callback"/> shortly after every midnight (views whose "today" turned), until disposed.
    /// </summary>
    public IDisposable EveryNewDay(Action callback)
    {
        var late = TimeSpan.FromSeconds(1);
        ITimer? timer = null;
        timer = time.CreateTimer(_ =>
        {
            try { callback(); }
            finally { timer?.Change(UntilTomorrow + late, Timeout.InfiniteTimeSpan); }
        }, null, UntilTomorrow + late, Timeout.InfiniteTimeSpan);
        return timer;
    }

    /// <summary>The day a task is shown for: a past day counts as today.</summary>
    public DateOnly? Effective(DateOnly? due) => due is { } d && d < Today ? Today : due;

    /// <summary>Planned for today (or a past day).</summary>
    public bool IsDue(DateOnly? due) => due is { } d && d <= Today;

    private static readonly string[] Weekdays = ["Sonntag", "Montag", "Dienstag", "Mittwoch", "Donnerstag", "Freitag", "Samstag"];

    /// <summary>"Heute", "Morgen", a weekday within the next week, else the date ("24.12.", another year "03.01.2028").</summary>
    public string Label(DateOnly due)
    {
        var today = Today;
        var day = due < today ? today : due;
        var days = day.DayNumber - today.DayNumber;
        return days switch
        {
            0 => "Heute",
            1 => "Morgen",
            < 7 => Weekdays[(int)day.DayOfWeek],
            _ => day.Year == today.Year ? day.ToString("dd.MM.") : day.ToString("dd.MM.yyyy"),
        };
    }
}

internal sealed class TaskItemConfiguration : IEntityTypeConfiguration<TaskItem>
{
    public void Configure(EntityTypeBuilder<TaskItem> e)
    {
        e.ToTable("tasks_task");
        e.HasIndex(x => new { x.ContextId, x.DeletedAt, x.CompletedAt });
    }
}

/// <summary><c>data</c> of <c>tasks.context</c> (API documentation).</summary>
[Description("data of entity type tasks.context")]
public sealed record TaskContextData(
    Guid Id, DateTime CreatedAt, DateTime ModifiedAt, DateTime? DeletedAt, long Version,
    string Name,
    [property: Description("Optional accent colour. Unknown values must be preserved.")] string? Color,
    double Position) : SyncDataBase(Id, CreatedAt, ModifiedAt, DeletedAt, Version);

/// <summary><c>recurrence</c> of <c>tasks.task</c> (API documentation; <see cref="TaskRecurrence"/>).</summary>
[Description("recurrence of a tasks.task")]
public sealed record TaskRecurrenceData(
    [property: Description("iCalendar RRULE without DTSTART: FREQ=DAILY|WEEKLY|MONTHLY|YEARLY, INTERVAL, BYDAY (with a place 1..5/-1..-5 for monthly and yearly), BYMONTHDAY (also negative), BYMONTH, BYSETPOS, UNTIL (yyyyMMdd). A day of the month that a month lacks is its last day. Any other KEY=VALUE;… is accepted and must be preserved (ticking off then finishes the task); the server normalises a rule it understands.")] string Rule,
    [property: Description("\"due\": fixed rhythm (the first day of the rule after both the planned day and the day it was ticked off); \"done\": the interval counted from the day it was ticked off (only for a plain interval, else as due). Other values must be preserved.")] string From,
    [property: Description("yyyy-MM-dd the rhythm is anchored on (its first day).")] string Start,
    [property: Description("Times left, whole number ≥ 1, one less with each tick; ticking off at 1 finishes the task. Left out = no limit.")] int? Remaining = null,
    [property: Description("The words it was recognised from (at most 200 characters). Left out when none.")] string? Input = null);

/// <summary><c>data</c> of <c>tasks.task</c> (API documentation).</summary>
[Description("data of entity type tasks.task")]
public sealed record TaskItemData(
    Guid Id, DateTime CreatedAt, DateTime ModifiedAt, DateTime? DeletedAt, long Version,
    [property: Description("tasks.context the task belongs to (not core.context).")] Guid ContextId,
    [property: Description("Required, not empty, at most 500 characters; stored trimmed.")] string Title,
    [property: Description("Basic Markdown (as stickies.sticky content), null if none.")] string? Description,
    [property: Description("1 (highest), 2, 3 or null for none. Other whole numbers ≥ 1 must be preserved and shown as none.")] int? Priority,
    [property: Description("Ascending manual order within the context.")] double Position,
    [property: Description("When it was done, null = open.")] DateTime? CompletedAt,
    [property: Description("Icon as SVG, same rules as shopping.product icon. Drawn by the server from the title for open tasks; set it to null to have it drawn again. A write that changes the title clears the icon (it is drawn anew) unless it brings a different icon itself.")] string? Icon,
    [property: Description("Planned day as yyyy-MM-dd (no time, no zone), null = none. Left out when none. A past day counts as today; the server moves open tasks of days before yesterday (in its time zone) to yesterday.")] string? DueDate = null,
    [property: Description("What was typed into the quick entry, as typed (at most 1000 characters); title, priority and day were taken from it. Left out (or null) when the task was made otherwise.")] string? Input = null,
    [property: Description("True while the server's AI has not yet looked at input (typos, day and priority words): it may then still change title, priority and dueDate. A client sets it with input; whoever changes title, priority or dueDate first sets it to false. Left out when there is no input.")] bool? InputPending = null,
    [property: Description("Repeats (TaskRecurrenceData), null = not. Ticking off a recurring task sets dueDate to the next day and lastDoneAt, not completedAt; completedAt with lastDoneAt equal to it finishes it for good (completedAt alone, as from an app that does not know recurrences, moves it on). Unknown fields must be preserved. Left out when none.")] TaskRecurrenceData? Recurrence = null,
    [property: Description("When a recurring task was last ticked off (or finished), null = never. Left out when none.")] DateTime? LastDoneAt = null,
    [property: Description("Reminders (TaskReminderData), at most 20; only Android notifies. Unknown types and fields must be preserved. Left out when none (an empty list is stored as none).")] IReadOnlyList<TaskReminderData>? Reminders = null) : SyncDataBase(Id, CreatedAt, ModifiedAt, DeletedAt, Version);
