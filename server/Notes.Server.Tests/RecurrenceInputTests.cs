using System.Globalization;
using System.Text.Json.Nodes;
using Notes.Modules.Tasks;

namespace Notes.Server.Tests;

/// <summary>Same cases as the apps' (<c>api/task-recurrence-input-cases.json</c>): both must recognise the same recurrence.</summary>
public sealed class RecurrenceInputTests
{
    private static JsonNode Cases() => JsonNode.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "task-recurrence-input-cases.json")))!;

    public static TheoryData<string> SharedCases()
    {
        var data = new TheoryData<string>();
        foreach (var c in Cases()["cases"]!.AsArray()) data.Add(c!["input"]!.GetValue<string>());
        return data;
    }

    [Theory]
    [MemberData(nameof(SharedCases))]
    public void Shared_cases_match_the_apps(string input)
    {
        var doc = Cases();
        var today = DateOnly.Parse(doc["today"]!.GetValue<string>(), CultureInfo.InvariantCulture);
        var c = doc["cases"]!.AsArray().First(x => x!["input"]!.GetValue<string>() == input)!;

        var parsed = TaskInput.Parse(input, today);

        Assert.Equal(c["title"]!.GetValue<string>(), parsed.Title);
        Assert.Equal(c["priority"]?.GetValue<int>(), parsed.Priority);
        Assert.Equal(c["dueDate"]?.GetValue<string>(), parsed.DueDate?.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture));
        if (c["recurrence"] is not JsonObject r)
        {
            Assert.Null(parsed.Recurrence);
            Assert.DoesNotContain(parsed.Spans, s => s.Kind == TaskInput.Kind.Recurrence);
            return;
        }
        var text = r["text"]!.GetValue<string>();
        var start = input.IndexOf(text, StringComparison.Ordinal);
        Assert.Equal(new TaskInput.Span(start, start + text.Length, TaskInput.Kind.Recurrence), Assert.Single(parsed.Spans, s => s.Kind == TaskInput.Kind.Recurrence));
        Assert.Equal(new TaskRecurrence(r["rule"]!.GetValue<string>(), r["from"]!.GetValue<string>(),
            DateOnly.Parse(r["start"]!.GetValue<string>(), CultureInfo.InvariantCulture), r["remaining"]?.GetValue<int>(), text), parsed.Recurrence);
    }
}

public sealed class RecurrenceInputRobustnessTests
{
    /// <summary>Odd inputs never throw: impossible days and numbers are just not a recurrence.</summary>
    [Theory]
    [InlineData("jeden 31.2.")]
    [InlineData("jeden 0.")]
    [InlineData("jeden 99.")]
    [InlineData("alle 0 Tage putzen")]
    [InlineData("alle 999 Jahre feiern")]
    [InlineData("jeden Tag 0 mal")]
    [InlineData("jeden Tag 999 mal")]
    [InlineData("jeden Montag ab 31.2.")]
    [InlineData("jeden Montag bis gestern")]
    [InlineData("täglich bis 1.1.2020")]
    [InlineData("jeden 5. Montag im Februar")]
    [InlineData("jedes Jahr am 30.2.")]
    [InlineData("jeden 29. Februar Schaltjahr")]
    [InlineData("jeden jeden jeden Montag")]
    [InlineData("fest fest alle 2 Wochen")]
    [InlineData("alle zwölf Monate für 999 Jahre")]
    [InlineData("jeden Mo und und Fr")]
    [InlineData("montags, dienstags, und mittwochs")]
    [InlineData("Test täglich ab 1.6.9999 für 3 Jahre")]
    [InlineData("nächste Woche Tee täglich für 3 Tage")]
    [InlineData("")]
    [InlineData("   ")]
    public void Odd_inputs_do_not_throw(string input)
    {
        var parsed = TaskInput.Parse(input, new DateOnly(2026, 12, 10));

        if (parsed.Recurrence is { } r) Assert.NotNull(r.First());
    }
}
