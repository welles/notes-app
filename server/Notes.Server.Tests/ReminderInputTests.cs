using System.Globalization;
using System.Text.Json.Nodes;
using Notes.Modules.Tasks;

namespace Notes.Server.Tests;

/// <summary>Same cases as the apps' (<c>api/task-reminder-input-cases.json</c>): both must recognise the same reminders.</summary>
public sealed class ReminderInputTests
{
    private static JsonNode Cases() => JsonNode.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "task-reminder-input-cases.json")))!;

    public static TheoryData<string> Inputs()
    {
        var data = new TheoryData<string>();
        foreach (var c in Cases()["cases"]!.AsArray()) data.Add(c!["input"]!.GetValue<string>());
        return data;
    }

    [Theory]
    [MemberData(nameof(Inputs))]
    public void Shared_case(string input)
    {
        var doc = Cases();
        var c = doc["cases"]!.AsArray().First(x => x!["input"]!.GetValue<string>() == input)!;
        var today = DateOnly.Parse(doc["today"]!.GetValue<string>(), CultureInfo.InvariantCulture);
        var now = TimeOnly.Parse(doc["now"]!.GetValue<string>(), CultureInfo.InvariantCulture);
        var places = doc["places"]!.AsArray().Select(p => new PlaceName(Guid.Parse(p!["id"]!.GetValue<string>()), p["name"]!.GetValue<string>())).ToList();

        var parsed = TaskInput.Parse(input, today, now: now, places: places);

        Assert.Equal(c["title"]!.GetValue<string>(), parsed.Title);
        Assert.Equal(c["dueDate"]?.GetValue<string>(), parsed.DueDate?.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture));
        Assert.Equal(c["priority"]?.GetValue<int>(), parsed.Priority);
        Assert.Equal(c["recurrenceRule"]?.GetValue<string>(), parsed.Recurrence?.Rule);
        Assert.Equal(c["reminders"]!.ToJsonString(), TaskReminders.ToJson(parsed.Reminders)?.ToJsonString() ?? "[]");
        var spans = c["spans"]!.AsArray().Select(s => (s!["start"]!.GetValue<int>(), s["end"]!.GetValue<int>(), s["kind"]!.GetValue<string>())).ToList();
        Assert.Equal(spans, parsed.Spans.Select(s => (s.Start, s.End, s.Kind.ToString().ToLowerInvariant())).ToList());
    }

    [Fact]
    public void Without_places_and_now_a_time_is_today()
    {
        var parsed = TaskInput.Parse("Bäcker um 8", new DateOnly(2026, 12, 8));

        Assert.Equal(new DateOnly(2026, 12, 8), parsed.DueDate);
        Assert.Equal([new DueReminder(new TimeOnly(8, 0))], parsed.Reminders);
    }
}
