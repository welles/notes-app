using System.ComponentModel;
using System.Globalization;
using System.Text.Json.Nodes;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Metadata.Builders;
using Notes.Core.Sync;

namespace Notes.Modules.Tasks;

/// <summary>
/// A reminder of a task (<c>reminders</c>, <c>docs/task-reminders.md</c>). Only Android notifies; the server keeps and
/// checks them, the web shows and edits them.
/// </summary>
public abstract record TaskReminder
{
    /// <summary>The <c>type</c> in JSON.</summary>
    public abstract string Type { get; }

    internal abstract JsonObject ToJson();
}

/// <summary>"Datum &amp; Uhrzeit": once, at a wall-clock time of the device (no zone, like <c>dueDate</c>).</summary>
public sealed record AtReminder(DateTime At) : TaskReminder
{
    public override string Type => "at";

    /// <summary>Minutes only, kind unspecified.</summary>
    public DateTime At { get; init; } = DateTime.SpecifyKind(new DateTime(At.Year, At.Month, At.Day, At.Hour, At.Minute, 0), DateTimeKind.Unspecified);

    internal override JsonObject ToJson() => new() { ["type"] = Type, ["at"] = At.ToString(TaskReminders.AtFormat, CultureInfo.InvariantCulture) };
}

/// <summary>"Am Tag der Aufgabe": at <see cref="Time"/> on the task's day, or <see cref="DaysBefore"/> days before; rests without a day.</summary>
public sealed record DueReminder(TimeOnly Time, int DaysBefore = 0) : TaskReminder
{
    public override string Type => "due";

    public TimeOnly Time { get; init; } = new(Time.Hour, Time.Minute);

    /// <summary>When it is due for a task on <paramref name="due"/> (wall-clock time), null without a day.</summary>
    public DateTime? On(DateOnly? due) => due is { } d && d.DayNumber >= DaysBefore ? d.AddDays(-DaysBefore).ToDateTime(Time) : null;

    internal override JsonObject ToJson()
    {
        var o = new JsonObject { ["type"] = Type, ["time"] = Time.ToString(TaskReminders.TimeFormat, CultureInfo.InvariantCulture) };
        if (DaysBefore != 0) o["daysBefore"] = DaysBefore;
        return o;
    }
}

/// <summary>"Ort": on arriving at (<c>arrive</c>) or leaving (<c>leave</c>) a <see cref="TaskPlace"/>.</summary>
public sealed record PlaceReminder(Guid PlaceId, string On) : TaskReminder
{
    public const string Arrive = "arrive";
    public const string Leave = "leave";

    public override string Type => "place";

    internal override JsonObject ToJson() => new() { ["type"] = Type, ["placeId"] = PlaceId.ToString(), ["on"] = On };
}

/// <summary>Reading, checking and writing <c>reminders</c>.</summary>
public static class TaskReminders
{
    public const int MaxCount = 20;
    public const int MaxDaysBefore = 365;
    internal const string AtFormat = "yyyy-MM-dd'T'HH:mm";
    internal const string TimeFormat = "HH:mm";
    private const int MaxEntryLength = 2000;
    private static readonly System.Text.Json.JsonSerializerOptions Unescaped = new() { Encoder = System.Text.Encodings.Web.JavaScriptEncoder.UnsafeRelaxedJsonEscaping };

    /// <summary>
    /// Checks <c>reminders</c> as sent (null or a list of objects with a <c>type</c>; known types with valid fields) and
    /// returns what to store: null for none (also for an empty list), else the list with unknown types and fields kept.
    /// </summary>
    public static string? Check(JsonNode? node)
    {
        if (node is null) return null;
        if (node is not JsonArray list) throw new SyncDataException("'reminders' must be null or a list.");
        if (list.Count > MaxCount) throw new SyncDataException($"'reminders' must have at most {MaxCount} entries.");
        if (list.Count == 0) return null;
        var copy = new JsonArray();
        foreach (var entry in list)
        {
            if (entry is not JsonObject o) throw new SyncDataException("'reminders' entries must be objects.");
            if (JsonFields.String(o["type"], "reminders.type") is not { Length: > 0 and <= 20 } type)
                throw new SyncDataException("'reminders.type' must be a short text.");
            var clean = o.DeepClone().AsObject();
            switch (type)
            {
                case "at":
                    if (!TryAt(JsonFields.String(o["at"], "reminders.at"), out _)) throw new SyncDataException("'reminders.at' must be a local time as yyyy-MM-ddTHH:mm.");
                    break;
                case "due":
                    if (!TryTime(JsonFields.String(o["time"], "reminders.time"), out _)) throw new SyncDataException("'reminders.time' must be a time as HH:mm.");
                    if (o["daysBefore"] is { } before)
                    {
                        var n = JsonFields.Double(before, "reminders.daysBefore");
                        if (n < 0 || n > MaxDaysBefore || n != Math.Floor(n)) throw new SyncDataException($"'reminders.daysBefore' must be left out or a whole number from 0 to {MaxDaysBefore}.");
                        clean["daysBefore"] = (int)n; // as a plain whole number (1.0 would not read back as one)
                    }
                    break;
                case "place":
                    clean["placeId"] = JsonFields.Guid(o["placeId"], "reminders.placeId").ToString(); // one spelling for all clients
                    if (JsonFields.String(o["on"], "reminders.on") is not { Length: > 0 and <= 20 }) throw new SyncDataException("'reminders.on' must be \"arrive\" or \"leave\".");
                    break;
            }
            if (clean.ToJsonString(Unescaped).Length > MaxEntryLength) throw new SyncDataException($"'reminders' entries must be at most {MaxEntryLength} characters.");
            copy.Add(clean);
        }
        return copy.ToJsonString();
    }

    /// <summary>The reminders this version understands (unknown types and values are left out).</summary>
    public static IReadOnlyList<TaskReminder> Read(string? json)
    {
        if (json is null || JsonNode.Parse(json) is not JsonArray list) return [];
        var reminders = new List<TaskReminder>();
        foreach (var o in list.OfType<JsonObject>())
        {
            try
            {
                switch (JsonFields.String(o["type"], "type"))
                {
                    case "at" when TryAt(JsonFields.String(o["at"], "at"), out var at):
                        reminders.Add(new AtReminder(at));
                        break;
                    case "due" when TryTime(JsonFields.String(o["time"], "time"), out var time):
                        reminders.Add(new DueReminder(time, o["daysBefore"] is { } d ? (int)JsonFields.Double(d, "daysBefore") : 0));
                        break;
                    case "place" when JsonFields.String(o["on"], "on") is PlaceReminder.Arrive or PlaceReminder.Leave:
                        reminders.Add(new PlaceReminder(JsonFields.Guid(o["placeId"], "placeId"), JsonFields.String(o["on"], "on")!));
                        break;
                }
            }
            catch (SyncDataException)
            {
                // Checked when it came in; a field of an unexpected type is one this version does not understand.
            }
        }
        return reminders;
    }

    /// <summary>
    /// <c>reminders</c> to send for <paramref name="known"/>, keeping the entries of <paramref name="previous"/> that this
    /// version does not understand (a newer version's); null when there are none.
    /// </summary>
    public static JsonArray? ToJson(IEnumerable<TaskReminder> known, string? previous = null)
    {
        var list = new JsonArray();
        // Entries this version understands, by what they mean: one written again keeps its unknown fields.
        var understood = new List<(TaskReminder Reminder, JsonObject Source)>();
        if (previous is not null && JsonNode.Parse(previous) is JsonArray old)
            foreach (var o in old.OfType<JsonObject>())
            {
                if (Read(new JsonArray(o.DeepClone()).ToJsonString()) is [var r]) understood.Add((r, o));
                else list.Add(o.DeepClone());
            }
        foreach (var r in known)
        {
            var index = understood.FindIndex(u => u.Reminder == r);
            if (index < 0)
            {
                list.Add(r.ToJson());
                continue;
            }
            var merged = understood[index].Source.DeepClone().AsObject();
            understood.RemoveAt(index);
            foreach (var (key, value) in r.ToJson()) merged[key] = value?.DeepClone();
            if (r is DueReminder { DaysBefore: 0 }) merged.Remove("daysBefore");
            list.Add(merged);
        }
        return list.Count == 0 ? null : list;
    }

    /// <summary>How many entries of <paramref name="json"/> this version does not understand (kept when writing).</summary>
    public static int Unknown(string? json) =>
        json is not null && JsonNode.Parse(json) is JsonArray list ? list.Count - Read(json).Count : 0;

    /// <summary>A time reminder whose time has passed (wall-clock <paramref name="now"/>); places never pass.</summary>
    public static bool IsPast(TaskReminder reminder, DateOnly? due, DateTime now) => reminder switch
    {
        AtReminder a => a.At < now,
        DueReminder d => d.On(due) is { } at && at < now,
        _ => false,
    };

    /// <summary>Same reminders, regardless of how the JSON is spelled.</summary>
    public static bool SameJson(string? a, string? b) =>
        a == b || (a is not null && b is not null && JsonNode.DeepEquals(JsonNode.Parse(a), JsonNode.Parse(b)));

    /// <summary>
    /// "14.12. um 15:00", "Am Tag um 19:00", "1 Tag vorher um 18:00", "Ankunft: Arbeit" (<paramref name="placeName"/> gives the
    /// name of a place, null for one that is gone).
    /// </summary>
    public static string Label(TaskReminder reminder, DateOnly today, Func<Guid, string?>? placeName = null) => reminder switch
    {
        AtReminder a => $"{Day(DateOnly.FromDateTime(a.At), today)} um {a.At.ToString(TimeFormat, CultureInfo.InvariantCulture)}",
        DueReminder { DaysBefore: 0 } d => $"Am Tag um {d.Time.ToString(TimeFormat, CultureInfo.InvariantCulture)}",
        DueReminder d => $"{d.DaysBefore} {(d.DaysBefore == 1 ? "Tag" : "Tage")} vorher um {d.Time.ToString(TimeFormat, CultureInfo.InvariantCulture)}",
        PlaceReminder p => $"{(p.On == PlaceReminder.Leave ? "Verlassen" : "Ankunft")}: {placeName?.Invoke(p.PlaceId) ?? "Ort gelöscht"}",
        _ => "Erinnerung",
    };

    private static string Day(DateOnly day, DateOnly today) => (day.DayNumber - today.DayNumber) switch
    {
        0 => "Heute",
        1 => "Morgen",
        _ => day.Year == today.Year ? day.ToString("dd.MM.", CultureInfo.InvariantCulture) : day.ToString("dd.MM.yyyy", CultureInfo.InvariantCulture),
    };

    internal static bool TryAt(string? text, out DateTime at) =>
        DateTime.TryParseExact(text, AtFormat, CultureInfo.InvariantCulture, DateTimeStyles.None, out at);

    internal static bool TryTime(string? text, out TimeOnly time) =>
        TimeOnly.TryParseExact(text, TimeFormat, CultureInfo.InvariantCulture, DateTimeStyles.None, out time);
}

/// <summary>
/// A place for reminders ("Zuhause", "Arbeit", …). Entity type <c>tasks.place</c>, not in a context: one place serves all of
/// them. Without coordinates it is named but not set yet.
/// </summary>
[SyncEntityType(TypeName)]
public sealed class TaskPlace : SyncEntity
{
    public const string TypeName = "tasks.place";
    public const int MaxNameLength = 100;
    public const int MaxAddressLength = 500;
    public const int DefaultRadius = 150;
    public const int MinRadius = 50;
    public const int MaxRadius = 10_000;

    /// <summary>Suggested when one is added.</summary>
    public static readonly IReadOnlyList<string> Suggestions = ["Zuhause", "Arbeit"];

    public string Name { get; set; } = "";

    /// <summary>WGS 84, both or neither.</summary>
    public double? Latitude { get; set; }

    public double? Longitude { get; set; }

    /// <summary>Metres, null = <see cref="DefaultRadius"/>.</summary>
    public int? Radius { get; set; }

    /// <summary>Free text for display only.</summary>
    public string? Address { get; set; }

    public double Position { get; set; }

    [System.ComponentModel.DataAnnotations.Schema.NotMapped]
    public bool IsSet => Latitude is not null && Longitude is not null;
}

internal sealed class TaskPlaceConfiguration : IEntityTypeConfiguration<TaskPlace>
{
    public void Configure(EntityTypeBuilder<TaskPlace> e) => e.ToTable("tasks_place");
}

/// <summary>Last write wins; a place's coordinates come in as a pair.</summary>
public sealed class TaskPlaceSyncHandler : SyncHandler<TaskPlace>
{
    public override Type DataSchema => typeof(TaskPlaceData);

    protected override IReadOnlyCollection<string> Fields { get; } = ["name", "latitude", "longitude", "radius", "address", "position"];

    protected override string? Invalid(TaskPlace e) =>
        string.IsNullOrWhiteSpace(e.Name) ? "'name' is required."
        : (e.Latitude is null) != (e.Longitude is null) ? "'latitude' and 'longitude' must be both set or both null." : null;

    protected override void Write(TaskPlace e, JsonObject data)
    {
        data["name"] = e.Name;
        data["latitude"] = e.Latitude;
        data["longitude"] = e.Longitude;
        data["radius"] = e.Radius;
        data["address"] = e.Address;
        data["position"] = e.Position;
    }

    protected override Action<TaskPlace> Parse(JsonObject data)
    {
        var hasName = JsonFields.Has(data, "name", out var nameNode);
        var name = hasName ? Name(nameNode) : "";
        var hasLat = JsonFields.Has(data, "latitude", out var latNode);
        var lat = hasLat ? Coordinate(latNode, "latitude", 90) : null;
        var hasLon = JsonFields.Has(data, "longitude", out var lonNode);
        var lon = hasLon ? Coordinate(lonNode, "longitude", 180) : null;
        var hasRadius = JsonFields.Has(data, "radius", out var radiusNode);
        var radius = hasRadius ? Radius(radiusNode) : null;
        var hasAddress = JsonFields.Has(data, "address", out var addressNode);
        var address = hasAddress ? JsonFields.String(addressNode, "address")?.Trim() is { Length: > 0 } a ? a : null : null;
        if (address is { Length: > TaskPlace.MaxAddressLength }) throw new SyncDataException($"'address' must be at most {TaskPlace.MaxAddressLength} characters.");
        var hasPosition = JsonFields.Has(data, "position", out var positionNode);
        var position = hasPosition && positionNode is not null ? JsonFields.Double(positionNode, "position") : 0;
        return e =>
        {
            if (hasName) e.Name = name;
            if (hasLat) e.Latitude = lat;
            if (hasLon) e.Longitude = lon;
            if (hasRadius) e.Radius = radius;
            if (hasAddress) e.Address = address;
            if (hasPosition) e.Position = position;
        };
    }

    private static string Name(JsonNode? node)
    {
        var name = JsonFields.String(node, "name")?.Trim();
        if (string.IsNullOrEmpty(name)) throw new SyncDataException("'name' must not be empty.");
        if (name.Length > TaskPlace.MaxNameLength) throw new SyncDataException($"'name' must be at most {TaskPlace.MaxNameLength} characters.");
        return name;
    }

    private static double? Coordinate(JsonNode? node, string name, double max)
    {
        if (node is null) return null;
        var value = JsonFields.Double(node, name);
        return value >= -max && value <= max ? value : throw new SyncDataException($"'{name}' must be null or a number from -{max} to {max}.");
    }

    private static int? Radius(JsonNode? node)
    {
        if (node is null) return null;
        var value = JsonFields.Double(node, "radius");
        return value >= TaskPlace.MinRadius && value <= TaskPlace.MaxRadius && value == Math.Floor(value)
            ? (int)value
            : throw new SyncDataException($"'radius' must be null or a whole number of metres from {TaskPlace.MinRadius} to {TaskPlace.MaxRadius}.");
    }
}

/// <summary><c>data</c> of <c>tasks.place</c> (API documentation).</summary>
[Description("data of entity type tasks.place: a place for reminders (not in a context).")]
public sealed record TaskPlaceData(
    Guid Id, DateTime CreatedAt, DateTime ModifiedAt, DateTime? DeletedAt, long Version,
    [property: Description("Required, not empty, at most 100 characters; stored trimmed.")] string Name,
    [property: Description("WGS 84 latitude (-90..90); null together with longitude while the place is not set yet.")] double? Latitude,
    [property: Description("WGS 84 longitude (-180..180); null together with latitude.")] double? Longitude,
    [property: Description("Metres, whole number 50..10000; null = 150.")] int? Radius,
    [property: Description("Free text for display, null if none.")] string? Address,
    [property: Description("Ascending manual order.")] double Position) : SyncDataBase(Id, CreatedAt, ModifiedAt, DeletedAt, Version);

/// <summary>An entry of <c>reminders</c> of <c>tasks.task</c> (API documentation).</summary>
[Description("reminder of a tasks.task. Other types, values and fields must be preserved and ignored.")]
public sealed record TaskReminderData(
    [property: Description("\"at\": once at a local time; \"due\": on the task's day (rests without dueDate); \"place\": on arriving at or leaving a tasks.place.")] string Type,
    [property: Description("type at: local wall-clock time yyyy-MM-ddTHH:mm (no zone; the device's).")] string? At = null,
    [property: Description("type due: local time HH:mm.")] string? Time = null,
    [property: Description("type due: whole number 0..365 of days before the task's day; left out = 0.")] int? DaysBefore = null,
    [property: Description("type place: id of a tasks.place; a deleted place or one without coordinates makes it rest.")] Guid? PlaceId = null,
    [property: Description("type place: \"arrive\" or \"leave\".")] string? On = null);
