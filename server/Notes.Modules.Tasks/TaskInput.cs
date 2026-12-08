using System.Globalization;
using System.Text.RegularExpressions;

namespace Notes.Modules.Tasks;

/// <summary>
/// Quick entry of a task in one line ("P1 Heute Email an Chef schreiben"): a priority (P1–P3) and the first day word
/// (heute, morgen, übermorgen, a weekday, "nächste Woche", "in 3 Tagen", "am 24.12.") are taken out of the title.
/// <see cref="TaskInputReader"/> looks at the original input once more with the AI (typos, what this misses). Same
/// rules and cases as the apps' <c>TaskInput</c> (<c>api/task-input-cases.json</c>).
/// </summary>
public static partial class TaskInput
{
    public enum Kind { Priority, Date }

    /// <summary>[Start, End) in the input.</summary>
    public sealed record Span(int Start, int End, Kind Kind);

    public sealed record Parsed(string Title, int? Priority, DateOnly? DueDate, IReadOnlyList<Span> Spans);

    private static readonly string[] Weekdays = ["montag", "dienstag", "mittwoch", "donnerstag", "freitag", "samstag", "sonntag"];

    [GeneratedRegex(@"(?<![\p{L}\p{N}])[pP]([1-3])(?![\p{L}\p{N}])")]
    private static partial Regex PriorityPattern();

    [GeneratedRegex(@"(?<![\p{L}\p{N}])(?:(?<rel>übermorgen|morgen|heute)|(?:(?:am|nächsten|kommenden|diesen)\s+)?(?<wd>montag|dienstag|mittwoch|donnerstag|freitag|samstag|sonntag)|(?:nächste|nächster|kommende)\s+woche|in\s+(?<n>\d{1,3}|einem|einer|zwei|drei)\s+(?<unit>tagen|tag|wochen|woche)|(?:am\s+)?(?<d>\d{1,2})\.(?<m>\d{1,2})\.(?<y>\d{4}|\d{2})?)(?![\p{L}\p{N}])",
        RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex DatePattern();

    [GeneratedRegex(@"\s+")]
    private static partial Regex Spaces();

    [GeneratedRegex(@"\s+([,;:])")]
    private static partial Regex SpaceBeforeSeparator();

    private static readonly char[] Separators = [' ', ',', ';', ':', '-', '–'];

    public static Parsed Parse(string input, DateOnly today)
    {
        var spans = new List<Span>();
        int? priority = null;
        if (PriorityPattern().Match(input) is { Success: true } p)
        {
            priority = p.Groups[1].Value[0] - '0';
            spans.Add(new(p.Index, p.Index + p.Length, Kind.Priority));
        }
        DateOnly? due = null;
        foreach (Match m in DatePattern().Matches(input))
        {
            if (spans.Any(s => m.Index < s.End && s.Start < m.Index + m.Length)) continue;
            if (Day(m, today) is not { } day) continue;
            due = day;
            spans.Add(new(m.Index, m.Index + m.Length, Kind.Date));
            break;
        }
        spans.Sort((a, b) => a.Start.CompareTo(b.Start));
        var rest = new System.Text.StringBuilder();
        var at = 0;
        foreach (var s in spans)
        {
            rest.Append(input, at, s.Start - at).Append(' ');
            at = s.End;
        }
        rest.Append(input, at, input.Length - at);
        var title = Clean(rest.ToString());
        // Only a day or a priority: that is the title then.
        return spans.Count == 0 || title.Length == 0 ? new(Clean(input), null, null, []) : new(title, priority, due, spans);
    }

    private static string Clean(string text)
    {
        var joined = Spaces().Replace(text, " ").Trim(Separators);
        // A separator left behind by a removed word ("Rechnung zahlen, morgen").
        return SpaceBeforeSeparator().Replace(joined, "$1").Trim(Separators);
    }

    private static DateOnly? Day(Match m, DateOnly today)
    {
        var text = m.Value.ToLowerInvariant();
        if (m.Groups["rel"] is { Success: true } rel)
            return rel.Value.ToLowerInvariant() switch
            {
                "heute" => today,
                "morgen" => today.AddDays(1),
                _ => today.AddDays(2),
            };
        if (m.Groups["wd"] is { Success: true } wd)
        {
            var target = Array.IndexOf(Weekdays, wd.Value.ToLowerInvariant()) + 1;
            var ahead = (target - IsoDay(today) + 7) % 7;
            return today.AddDays(ahead == 0 ? 7 : ahead);
        }
        if (text.EndsWith("woche", StringComparison.Ordinal) && !text.StartsWith("in", StringComparison.Ordinal))
            return today.AddDays(8 - IsoDay(today));
        if (m.Groups["unit"] is { Success: true } unit)
        {
            var n = m.Groups["n"].Value.ToLowerInvariant() switch
            {
                "einem" or "einer" => 1,
                "zwei" => 2,
                "drei" => 3,
                var v => int.Parse(v, CultureInfo.InvariantCulture),
            };
            return today.AddDays(unit.Value.StartsWith("woche", StringComparison.OrdinalIgnoreCase) ? n * 7 : n);
        }
        if (!m.Groups["d"].Success) return null;
        var d = int.Parse(m.Groups["d"].Value, CultureInfo.InvariantCulture);
        var mo = int.Parse(m.Groups["m"].Value, CultureInfo.InvariantCulture);
        int? y = m.Groups["y"].Success ? int.Parse(m.Groups["y"].Value, CultureInfo.InvariantCulture) is var v2 && v2 < 100 ? 2000 + v2 : v2 : null;
        var year = y ?? today.Year;
        if (!Valid(year, mo, d)) return null;
        var date = new DateOnly(year, mo, d);
        if (y is null && date < today) return Valid(year + 1, mo, d) ? new DateOnly(year + 1, mo, d) : null;
        return date;
    }

    private static bool Valid(int year, int month, int day) =>
        year is >= 1 and <= 9999 && month is >= 1 and <= 12 && day >= 1 && day <= DateTime.DaysInMonth(year, month);

    /// <summary>Monday 1 … Sunday 7.</summary>
    private static int IsoDay(DateOnly day) => day.DayOfWeek == DayOfWeek.Sunday ? 7 : (int)day.DayOfWeek;
}
