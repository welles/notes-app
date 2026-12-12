using System.Globalization;
using System.Text.RegularExpressions;

namespace Notes.Modules.Tasks;

/// <summary>A place the quick entry can name ("wenn ich zuhause bin"): its id and name.</summary>
public sealed record PlaceName(Guid Id, string Name);

/// <summary>
/// Reminders in the quick entry (docs/task-reminders.md, step 4), found by <see cref="TaskInput"/>: a time ("um 15 Uhr",
/// "9:30", "um 8") becomes a reminder on the task's day, a place by its name ("wenn ich zuhause bin", "bei Ankunft im
/// Büro", "wenn ich die Arbeit verlasse") a reminder on arriving or leaving. Same rules and cases as the apps'
/// <c>ReminderInput</c> (<c>api/task-reminder-input-cases.json</c>).
/// </summary>
public static partial class ReminderInput
{
    /// <summary>A time or place reminder at [Start, End) of the input.</summary>
    public sealed record Found(int Start, int End, TaskReminder Reminder);

    private const string S = @"[ \t ]+";

    // "um 15 Uhr", "15 Uhr", "15:30 Uhr", "15.30 Uhr", "um 15:30", "15:30", and "um 9" only at the end or before a comma and
    // the like ("um 2 Wochen verschieben", "um 8 Brötchen" are no times). Not the end of a range ("10-12 Uhr").
    [GeneratedRegex(@"(?<![\p{L}\p{N}.:\-–])(?:(?:um[ \t ]+)?(?<h>[01]?[0-9]|2[0-3])(?:[:.](?<m>[0-5][0-9]))?[ \t ]+uhr|um[ \t ]+(?<h>[01]?[0-9]|2[0-3]):(?<m>[0-5][0-9])|um[ \t ]+(?<h>[01]?[0-9]|2[0-3])(?=[ \t ]*(?:$|[,;!?]))|(?<h>[01]?[0-9]|2[0-3]):(?<m>[0-5][0-9]))(?![\p{L}\p{N}]|[.:][0-9])",
        RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex TimePattern();

    /// <summary>The first time in <paramref name="input"/> outside <paramref name="taken"/>.</summary>
    public static Found? FindTime(string input, IReadOnlyCollection<(int Start, int End)> taken)
    {
        foreach (Match m in TimePattern().Matches(input))
        {
            if (taken.Any(t => m.Index < t.End && t.Start < m.Index + m.Length)) continue;
            var time = new TimeOnly(int.Parse(m.Groups["h"].Value, CultureInfo.InvariantCulture), m.Groups["m"].Success ? int.Parse(m.Groups["m"].Value, CultureInfo.InvariantCulture) : 0);
            return new(m.Index, m.Index + m.Length, new DueReminder(time));
        }
        return null;
    }

    /// <summary>Other words for a place named "Zuhause".</summary>
    private static readonly string[] HomeWords = ["zuhause", "zu hause", "daheim"];

    /// <summary>The first place reminder in <paramref name="input"/> outside <paramref name="taken"/>, for one of <paramref name="places"/>.</summary>
    public static Found? FindPlace(string input, IReadOnlyList<PlaceName> places, IReadOnlyCollection<(int Start, int End)> taken)
    {
        if (places.Count == 0) return null;
        // Longest names first, so "Arbeit Süd" wins over "Arbeit".
        var names = new List<(string Pattern, Guid Id)>();
        foreach (var p in places.OrderByDescending(p => p.Name.Length))
        {
            var words = p.Name.Trim().Split([' ', '\t', ' '], StringSplitOptions.RemoveEmptyEntries);
            if (words.Length == 0) continue;
            names.Add((string.Join(S, words.Select(Regex.Escape)), p.Id));
            if (string.Equals(p.Name.Trim(), "Zuhause", StringComparison.OrdinalIgnoreCase))
                foreach (var w in HomeWords) names.Add((string.Join(S, w.Split(' ').Select(Regex.Escape)), p.Id));
        }
        var alternatives = string.Join("|", names.Select((n, i) => $"(?<p{i}>{n.Pattern})"));
        var place = $"(?:{alternatives})";
        var To = $"(?:in{S}der|in|im|bei{S}der|beim|bei|auf{S}der|an{S}der|am|zur|zum|zu)";
        var From = $"(?:von{S}der|von|vom|aus{S}der|aus{S}dem|aus|der|des)";
        var arrive = new[]
        {
            $@"wenn{S}ich{S}(?:{To}{S})?{place}{S}(?:bin|ankomme)",
            $@"(?:bei{S})?ankunft{S}(?:{To}{S})?{place}",
        };
        var leave = new[]
        {
            $@"wenn{S}ich{S}(?:(?:die|den|das){S})?{place}{S}verlasse",
            $@"beim{S}verlassen{S}(?:{From}{S})?{place}",
            $@"wenn{S}ich{S}(?:{From}{S})?{place}{S}(?:losgehe|losfahre|weggehe|wegfahre)",
        };
        Found? best = null;
        foreach (var (patterns, on) in new[] { (arrive, PlaceReminder.Arrive), (leave, PlaceReminder.Leave) })
            foreach (var pattern in patterns)
            {
                var regex = new Regex($@"(?<![\p{{L}}\p{{N}}]){pattern}(?![\p{{L}}\p{{N}}])", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);
                foreach (Match m in regex.Matches(input))
                {
                    if (taken.Any(t => m.Index < t.End && t.Start < m.Index + m.Length)) continue;
                    var index = Enumerable.Range(0, names.Count).First(i => m.Groups[$"p{i}"].Success);
                    if (best is null || m.Index < best.Start) best = new(m.Index, m.Index + m.Length, new PlaceReminder(names[index].Id, on));
                    break;
                }
            }
        // "wenn ich nach Hause komme": arriving at "Zuhause".
        if (places.FirstOrDefault(p => string.Equals(p.Name.Trim(), "Zuhause", StringComparison.OrdinalIgnoreCase)) is { } home
            && HomeComing().Match(input) is { Success: true } h && !taken.Any(t => h.Index < t.End && t.Start < h.Index + h.Length)
            && (best is null || h.Index < best.Start))
            best = new(h.Index, h.Index + h.Length, new PlaceReminder(home.Id, PlaceReminder.Arrive));
        return best;
    }

    [GeneratedRegex(@"(?<![\p{L}\p{N}])wenn[ \t ]+ich[ \t ]+nach[ \t ]+hause[ \t ]+komme(?![\p{L}\p{N}])", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex HomeComing();
}
