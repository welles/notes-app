using System.Globalization;
using System.Text.Json.Nodes;
using Notes.Modules.Tasks;

namespace Notes.Server.Tests;

/// <summary>Same cases as the apps' RecurrenceTest (<c>api/recurrence-cases.json</c>): both must compute the same days and texts.</summary>
public sealed class RecurrenceTests
{
    private static JsonNode Cases() => JsonNode.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "recurrence-cases.json")))!;

    private static TheoryData<int> Indexes(string section)
    {
        var data = new TheoryData<int>();
        for (var i = 0; i < Cases()[section]!.AsArray().Count; i++) data.Add(i);
        return data;
    }

    public static TheoryData<int> RuleCases() => Indexes("rules");
    public static TheoryData<int> NextCases() => Indexes("next");
    public static TheoryData<int> FirstCases() => Indexes("first");
    public static TheoryData<int> LabelCases() => Indexes("labels");

    private static DateOnly? Day(JsonNode? node) =>
        node is null ? null : DateOnly.ParseExact(node.GetValue<string>(), "yyyy-MM-dd", CultureInfo.InvariantCulture);

    private static TaskRecurrence Recurrence(JsonNode c) => new(
        c["rule"]!.GetValue<string>(), c["from"]!.GetValue<string>(), Day(c["start"])!.Value, c["remaining"]?.GetValue<int>());

    [Theory]
    [MemberData(nameof(RuleCases))]
    public void Rules(int index)
    {
        var c = Cases()["rules"]![index]!;
        var rule = c["rule"]!.GetValue<string>();

        Assert.Equal(c["wellFormed"]!.GetValue<bool>(), RecurrenceRule.IsWellFormed(rule));
        Assert.Equal(c["normalized"]?.GetValue<string>(), RecurrenceRule.Parse(rule)?.ToString());
    }

    [Theory]
    [MemberData(nameof(NextCases))]
    public void Next(int index)
    {
        var c = Cases()["next"]![index]!;

        var next = Recurrence(c).Next(Day(c["due"]), Day(c["today"])!.Value);

        Assert.True(Day(c["next"]) == next, $"{c["note"]}: expected {c["next"]}, got {next}");
    }

    [Theory]
    [MemberData(nameof(FirstCases))]
    public void First(int index)
    {
        var c = Cases()["first"]![index]!;

        Assert.Equal(Day(c["first"]), Recurrence(c).First());
    }

    [Theory]
    [MemberData(nameof(LabelCases))]
    public void Labels(int index)
    {
        var c = Cases()["labels"]![index]!;

        Assert.Equal(c["label"]!.GetValue<string>(), Recurrence(c).Label());
    }

    [Fact]
    public void Rules_are_written_the_same_in_every_culture()
    {
        var culture = CultureInfo.CurrentCulture;
        try
        {
            // Swedish writes a minus as U+2212 (with ICU).
            CultureInfo.CurrentCulture = new CultureInfo("sv-SE");
            Assert.Equal("FREQ=MONTHLY;BYMONTHDAY=-1", RecurrenceRule.Parse("FREQ=MONTHLY;BYMONTHDAY=-1")!.ToString());
            Assert.Equal("FREQ=MONTHLY;BYDAY=-1FR", RecurrenceRule.Parse("FREQ=MONTHLY;BYDAY=-1FR")!.ToString());
        }
        finally
        {
            CultureInfo.CurrentCulture = culture;
        }
    }

    [Fact]
    public void Preview_lists_the_next_days_as_if_done_on_each()
    {
        var r = new TaskRecurrence("FREQ=MONTHLY;BYDAY=1TH", TaskRecurrence.FromDue, new DateOnly(2026, 12, 3), Remaining: 3);

        Assert.Equal([new DateOnly(2027, 1, 7), new DateOnly(2027, 2, 4)], r.Preview(new DateOnly(2026, 12, 3), 5));
    }

    [Fact]
    public void Json_keeps_unknown_fields_of_the_recurrence_it_is_written_into()
    {
        var o = new JsonObject { ["rule"] = "FREQ=DAILY", ["from"] = "due", ["start"] = "2026-12-10", ["remaining"] = 2, ["later"] = true };
        var r = TaskRecurrence.FromJson(o)!;

        var written = (r with { Remaining = null, Rule = "FREQ=WEEKLY" }).ToJson(o.DeepClone().AsObject());

        Assert.Equal(new TaskRecurrence("FREQ=DAILY", "due", new DateOnly(2026, 12, 10), 2), r);
        Assert.Equal("""{"rule":"FREQ=WEEKLY","from":"due","start":"2026-12-10","later":true}""", written.ToJsonString());
        Assert.Null(TaskRecurrence.FromJson(new JsonObject { ["rule"] = "FREQ=DAILY", ["from"] = "due", ["start"] = "morgen" }));
    }
}
