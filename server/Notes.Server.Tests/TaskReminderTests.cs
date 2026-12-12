using System.Text.Json.Nodes;
using Notes.Core.Sync;
using Notes.Modules.Tasks;

namespace Notes.Server.Tests;

/// <summary>Reminders of tasks (<c>reminders</c>) and places (<c>tasks.place</c>) in the sync, and their model.</summary>
public sealed class TaskReminderTests
{
    private static readonly DateTime T0 = new(2026, 11, 20, 10, 0, 0, DateTimeKind.Utc);
    private static readonly Guid Place = Guid.Parse("019a9c00-0000-7000-8000-00000000f001");

    private static async Task<JsonObject> PulledAsync(TestApp app, Guid id) => (await app.PullAllAsync()).Last(e => e.Id == id).Data!;

    private static PushEnvelope Change(Guid id, long version, JsonObject data, DateTime? at = null) =>
        new(TaskItem.TypeName, id, version, at ?? T0.AddMinutes(1), false, data);

    [Fact]
    public async Task Reminders_round_trip_with_unknown_types_and_fields_kept()
    {
        await using var app = await TasksTests.CreateAsync();
        var id = Guid.CreateVersion7();
        var reminders = JsonNode.Parse($$"""
            [{"type":"at","at":"2026-12-14T15:00"},{"type":"due","time":"19:00"},{"type":"due","time":"18:00","daysBefore":1.0},
             {"type":"place","placeId":"{{Place}}","on":"arrive"},{"type":"weather","when":"rain"},{"type":"place","placeId":"{{Place}}","on":"near","later":1}]
            """);

        Assert.Equal(PushStatus.Accepted, (await app.PushOneAsync(TasksTests.NewTask(id, "Zahnarzt", extra: new() { ["reminders"] = reminders }))).Status);

        var data = await PulledAsync(app, id);
        Assert.Equal($$"""
            [{"type":"at","at":"2026-12-14T15:00"},{"type":"due","time":"19:00"},{"type":"due","time":"18:00","daysBefore":1},{"type":"place","placeId":"{{Place}}","on":"arrive"},{"type":"weather","when":"rain"},{"type":"place","placeId":"{{Place}}","on":"near","later":1}]
            """.Trim(), data["reminders"]!.ToJsonString());
        Assert.Equal<TaskReminder>(
            [new AtReminder(new DateTime(2026, 12, 14, 15, 0, 0)), new DueReminder(new TimeOnly(19, 0)), new DueReminder(new TimeOnly(18, 0), 1), new PlaceReminder(Place, "arrive")],
            (await app.Tasks.GetAsync(id))!.Reminders);
    }

    [Fact]
    public async Task A_task_without_reminders_is_written_as_before_and_an_empty_list_is_none()
    {
        await using var app = await TasksTests.CreateAsync();
        var (a, b) = (Guid.CreateVersion7(), Guid.CreateVersion7());
        await app.PushOneAsync(TasksTests.NewTask(a, "A"));
        await app.PushOneAsync(TasksTests.NewTask(b, "B", extra: new() { ["reminders"] = new JsonArray() }));

        Assert.False((await PulledAsync(app, a)).ContainsKey("reminders"));
        Assert.False((await PulledAsync(app, b)).ContainsKey("reminders"));
    }

    [Fact]
    public async Task A_write_without_the_field_keeps_them_and_null_removes_them()
    {
        await using var app = await TasksTests.CreateAsync();
        var id = Guid.CreateVersion7();
        await app.PushOneAsync(TasksTests.NewTask(id, "A", extra: new() { ["reminders"] = JsonNode.Parse("""[{"type":"due","time":"08:00"}]""") }));
        var version = (await app.Tasks.GetAsync(id))!.Version;

        await app.PushOneAsync(Change(id, version, new JsonObject { ["title"] = "B" }));
        Assert.Single((await app.Tasks.GetAsync(id))!.Reminders);

        await app.PushOneAsync(Change(id, (await app.Tasks.GetAsync(id))!.Version, new JsonObject { ["reminders"] = null }, T0.AddMinutes(2)));
        Assert.False((await PulledAsync(app, id)).ContainsKey("reminders"));
    }

    public static TheoryData<string> InvalidReminders => new()
    {
        """{"type":"at","at":"2026-12-14T15:00"}""",
        """[{"type":"at","at":"2026-12-14 15:00"}]""",
        """[{"type":"at","at":"2026-12-14T15:00:00"}]""",
        """[{"type":"at"}]""",
        """[{"type":"due","time":"7:00"}]""",
        """[{"type":"due","time":"25:00"}]""",
        """[{"type":"due","time":"07:00","daysBefore":-1}]""",
        """[{"type":"due","time":"07:00","daysBefore":366}]""",
        """[{"type":"due","time":"07:00","daysBefore":0.5}]""",
        """[{"type":"place","placeId":"zuhause","on":"arrive"}]""",
        """[{"type":"place","placeId":"019a9c00-0000-7000-8000-00000000f001"}]""",
        """[{"type":"place","placeId":"019a9c00-0000-7000-8000-00000000f001","on":""}]""",
        """[{"at":"2026-12-14T15:00"}]""",
        """[{"type":""}]""",
        """["at"]""",
        """[null]""",
    };

    [Theory]
    [MemberData(nameof(InvalidReminders))]
    public async Task Invalid_reminders_are_rejected(string json)
    {
        await using var app = await TasksTests.CreateAsync();

        var result = await app.PushOneAsync(TasksTests.NewTask(Guid.CreateVersion7(), "A", extra: new() { ["reminders"] = JsonNode.Parse(json) }));

        Assert.Equal(PushStatus.Rejected, result.Status);
        Assert.StartsWith(RejectReasons.InvalidData, result.Reason);
    }

    [Fact]
    public async Task More_than_twenty_reminders_or_an_oversized_one_are_rejected()
    {
        await using var app = await TasksTests.CreateAsync();
        var many = new JsonArray(Enumerable.Range(0, 21).Select(_ => (JsonNode)new JsonObject { ["type"] = "due", ["time"] = "08:00" }).ToArray());
        var big = new JsonArray(new JsonObject { ["type"] = "note", ["text"] = new string('x', 2000) });

        Assert.Equal(PushStatus.Rejected, (await app.PushOneAsync(TasksTests.NewTask(Guid.CreateVersion7(), "A", extra: new() { ["reminders"] = many }))).Status);
        Assert.Equal(PushStatus.Rejected, (await app.PushOneAsync(TasksTests.NewTask(Guid.CreateVersion7(), "A", extra: new() { ["reminders"] = big }))).Status);
    }

    [Fact]
    public void Writing_known_reminders_keeps_the_unknown_ones_of_before()
    {
        var before = $$"""[{"type":"due","time":"08:00"},{"type":"weather","when":"rain"},{"type":"place","placeId":"{{Place}}","on":"near"}]""";

        var json = TaskReminders.ToJson([new AtReminder(new DateTime(2026, 12, 14, 15, 0, 59))], before)!.ToJsonString();

        Assert.Equal($$"""[{"type":"weather","when":"rain"},{"type":"place","placeId":"{{Place}}","on":"near"},{"type":"at","at":"2026-12-14T15:00"}]""", json);
        Assert.Null(TaskReminders.ToJson([], """[{"type":"due","time":"08:00"}]"""));
    }

    [Fact]
    public void A_known_reminder_written_again_keeps_its_unknown_fields()
    {
        var before = """[{"type":"at","at":"2098-12-31T15:00","sound":"chime"},{"type":"due","time":"08:00","daysBefore":2,"x":1}]""";

        var json = TaskReminders.ToJson(
            [new AtReminder(new DateTime(2098, 12, 31, 15, 0, 0)), new DueReminder(new TimeOnly(8, 0), 2), new DueReminder(new TimeOnly(9, 0))], before)!.ToJsonString();

        Assert.Equal("""[{"type":"at","at":"2098-12-31T15:00","sound":"chime"},{"type":"due","time":"08:00","daysBefore":2,"x":1},{"type":"due","time":"09:00"}]""", json);
    }

    [Fact]
    public void Labels_do_not_depend_on_the_culture()
    {
        var culture = System.Globalization.CultureInfo.CurrentCulture;
        try
        {
            System.Globalization.CultureInfo.CurrentCulture = new System.Globalization.CultureInfo("fi-FI");
            Assert.Equal("Am Tag um 19:00", TaskReminders.Label(new DueReminder(new TimeOnly(19, 0)), new DateOnly(2026, 12, 12)));
        }
        finally
        {
            System.Globalization.CultureInfo.CurrentCulture = culture;
        }
    }

    [Fact]
    public void A_place_id_is_stored_in_one_spelling()
    {
        var json = TaskReminders.Check(JsonNode.Parse("""[{"type":"place","placeId":"019A9C0000007000800000000000F001","on":"arrive"},{"type":"due","time":"08:00","daysBefore":null}]"""));

        Assert.Equal($$"""[{"type":"place","placeId":"{{Place}}","on":"arrive"},{"type":"due","time":"08:00","daysBefore":null}]""", json);
        Assert.Equal<TaskReminder>([new PlaceReminder(Place, "arrive"), new DueReminder(new TimeOnly(8, 0))], TaskReminders.Read(json));
    }

    [Fact]
    public void A_reminder_on_the_tasks_day_follows_the_day()
    {
        var reminder = new DueReminder(new TimeOnly(18, 0), 1);

        Assert.Equal(new DateTime(2026, 12, 13, 18, 0, 0), reminder.On(new DateOnly(2026, 12, 14)));
        Assert.Null(reminder.On(null));
        Assert.Null(reminder.On(DateOnly.MinValue));
        Assert.Null(TaskReminders.Check(JsonNode.Parse("[]")));
        Assert.NotNull(TaskReminders.Check(new JsonArray(new JsonObject { ["type"] = "note", ["text"] = new string('ä', 1900) })));
    }

    [Fact]
    public void Labels()
    {
        var today = new DateOnly(2026, 12, 12);
        Assert.Equal("Heute um 15:00", TaskReminders.Label(new AtReminder(new DateTime(2026, 12, 12, 15, 0, 0)), today));
        Assert.Equal("Morgen um 07:05", TaskReminders.Label(new AtReminder(new DateTime(2026, 12, 13, 7, 5, 0)), today));
        Assert.Equal("24.12. um 18:00", TaskReminders.Label(new AtReminder(new DateTime(2026, 12, 24, 18, 0, 0)), today));
        Assert.Equal("03.01.2027 um 09:00", TaskReminders.Label(new AtReminder(new DateTime(2027, 1, 3, 9, 0, 0)), today));
        Assert.Equal("Am Tag um 19:00", TaskReminders.Label(new DueReminder(new TimeOnly(19, 0)), today));
        Assert.Equal("1 Tag vorher um 18:00", TaskReminders.Label(new DueReminder(new TimeOnly(18, 0), 1), today));
        Assert.Equal("2 Tage vorher um 18:00", TaskReminders.Label(new DueReminder(new TimeOnly(18, 0), 2), today));
        Assert.Equal("Ankunft: Arbeit", TaskReminders.Label(new PlaceReminder(Place, "arrive"), today, _ => "Arbeit"));
        Assert.Equal("Verlassen: Ort gelöscht", TaskReminders.Label(new PlaceReminder(Place, "leave"), today, _ => null));
    }

    private static PushEnvelope NewPlace(Guid id, JsonObject data) => new(TaskPlace.TypeName, id, null, T0, false, data);

    [Fact]
    public async Task A_place_round_trips_trimmed_and_without_a_context()
    {
        await using var app = await TasksTests.CreateAsync();
        var id = Guid.CreateVersion7();

        var result = await app.PushOneAsync(NewPlace(id, new JsonObject
        {
            ["name"] = "  Arbeit ", ["latitude"] = 48.137154, ["longitude"] = 11.576124, ["radius"] = 200.0, ["address"] = " Marienplatz 1 ", ["position"] = 0,
        }));

        Assert.Equal(PushStatus.Accepted, result.Status);
        var data = await PulledAsync(app, id);
        Assert.Equal("Arbeit", data["name"]!.GetValue<string>());
        Assert.Equal(48.137154, data["latitude"]!.GetValue<double>());
        Assert.Equal(200, data["radius"]!.GetValue<int>());
        Assert.Equal("Marienplatz 1", data["address"]!.GetValue<string>());
        Assert.False(data.ContainsKey("contextId"));
    }

    [Fact]
    public async Task A_place_can_be_named_first_and_set_later()
    {
        await using var app = await TasksTests.CreateAsync();
        var id = Guid.CreateVersion7();
        Assert.Equal(PushStatus.Accepted, (await app.PushOneAsync(NewPlace(id, new JsonObject { ["name"] = "Zuhause" }))).Status);
        var version = (await app.PullAllAsync()).Last(e => e.Id == id).Version;

        var result = await app.PushOneAsync(new PushEnvelope(TaskPlace.TypeName, id, version, T0.AddMinutes(1), false,
            new JsonObject { ["latitude"] = 52.5, ["longitude"] = 13.4 }));

        Assert.Equal(PushStatus.Accepted, result.Status);
        var data = await PulledAsync(app, id);
        Assert.Equal("Zuhause", data["name"]!.GetValue<string>());
        Assert.Equal(13.4, data["longitude"]!.GetValue<double>());
        Assert.Null(data["radius"]);
    }

    [Theory]
    [InlineData("""{"latitude":1,"longitude":2}""")]
    [InlineData("""{"name":"  "}""")]
    [InlineData("""{"name":"A","latitude":1}""")]
    [InlineData("""{"name":"A","latitude":91,"longitude":0}""")]
    [InlineData("""{"name":"A","latitude":0,"longitude":-181}""")]
    [InlineData("""{"name":"A","latitude":"48","longitude":"11"}""")]
    [InlineData("""{"name":"A","radius":49}""")]
    [InlineData("""{"name":"A","radius":10001}""")]
    [InlineData("""{"name":"A","radius":150.5}""")]
    [InlineData("""{"name":"A","address":7}""")]
    public async Task Invalid_places_are_rejected(string json)
    {
        await using var app = await TasksTests.CreateAsync();

        var result = await app.PushOneAsync(NewPlace(Guid.CreateVersion7(), JsonNode.Parse(json)!.AsObject()));

        Assert.Equal(PushStatus.Rejected, result.Status);
        Assert.StartsWith(RejectReasons.InvalidData, result.Reason);
    }

    [Fact]
    public async Task Long_names_and_addresses_are_rejected()
    {
        await using var app = await TasksTests.CreateAsync();

        Assert.Equal(PushStatus.Rejected, (await app.PushOneAsync(NewPlace(Guid.CreateVersion7(), new JsonObject { ["name"] = new string('a', 101) }))).Status);
        Assert.Equal(PushStatus.Rejected, (await app.PushOneAsync(NewPlace(Guid.CreateVersion7(), new JsonObject { ["name"] = "A", ["address"] = new string('a', 501) }))).Status);
    }
}
