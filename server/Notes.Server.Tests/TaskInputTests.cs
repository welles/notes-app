using System.Text.Json.Nodes;
using Notes.Modules.Tasks;

namespace Notes.Server.Tests;

public sealed class TaskInputTests
{
    public static TheoryData<string> SharedCases()
    {
        var data = new TheoryData<string>();
        foreach (var c in Cases()["cases"]!.AsArray()) data.Add(c!["input"]!.GetValue<string>());
        return data;
    }

    private static JsonNode Cases() => JsonNode.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "task-input-cases.json")))!;

    /// <summary>Same cases as the apps' TaskInputTest – both must recognise the same.</summary>
    [Theory]
    [MemberData(nameof(SharedCases))]
    public void Shared_cases_match_the_apps(string input)
    {
        var doc = Cases();
        var today = DateOnly.Parse(doc["today"]!.GetValue<string>(), System.Globalization.CultureInfo.InvariantCulture);
        var c = doc["cases"]!.AsArray().First(x => x!["input"]!.GetValue<string>() == input)!;

        var parsed = TaskInput.Parse(input, today, c["previous"]?.GetValue<string>());

        Assert.Equal(c["title"]!.GetValue<string>(), parsed.Title);
        Assert.Equal(c["priority"]?.GetValue<int>(), parsed.Priority);
        Assert.Equal(c["dueDate"]?.GetValue<string>(), parsed.DueDate?.ToString("yyyy-MM-dd", System.Globalization.CultureInfo.InvariantCulture));
        var spans = c["spans"]!.AsArray().Select(s => new TaskInput.Span(s!["start"]!.GetValue<int>(), s["end"]!.GetValue<int>(),
            s["kind"]!.GetValue<string>() == "priority" ? TaskInput.Kind.Priority : TaskInput.Kind.Date)).ToList();
        Assert.Equal(spans, parsed.Spans);
    }
}
