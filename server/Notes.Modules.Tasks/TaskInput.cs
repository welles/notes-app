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
    public enum Kind { Priority, Date, Recurrence, Time, Place }

    /// <summary>[Start, End) in the input.</summary>
    public sealed record Span(int Start, int End, Kind Kind);

    /// <summary>What the input says; <see cref="Recurrence"/> anchored on its first day, which is then <see cref="DueDate"/>.</summary>
    public sealed record Parsed(string Title, int? Priority, DateOnly? DueDate, IReadOnlyList<Span> Spans, TaskRecurrence? Recurrence = null,
        IReadOnlyList<TaskReminder>? Reminders = null)
    {
        /// <summary>A time ("um 15 Uhr", on the task's day) and a place reminder ("wenn ich zuhause bin"), as recognised.</summary>
        public IReadOnlyList<TaskReminder> Reminders { get; init; } = Reminders ?? [];
    }

    /// <summary>A day expression ("4.1.", "Montag", "morgen") starting right at <paramref name="index"/>, and where it ends.</summary>
    public sealed record DayMatch(DateOnly Day, int End);

    public static DayMatch? DayAt(string input, int index, DateOnly today) =>
        DatePattern().Match(input, index) is { Success: true } m && m.Index == index && Day(m, today) is { } day ? new(day, m.Index + m.Length) : null;

    private static readonly string[] Weekdays = ["montag", "dienstag", "mittwoch", "donnerstag", "freitag", "samstag", "sonntag"];

    [GeneratedRegex(@"(?<![\p{L}\p{N}])[pP]([1-3])(?![\p{L}\p{N}])")]
    private static partial Regex PriorityPattern();

    [GeneratedRegex(@"(?<![\p{L}\p{N}])(?:(?<rel>übermorgen|morgen|heute)|(?:(?:am|nächsten|kommenden|diesen)[ \t\u00A0]+)?(?<wd>montag|dienstag|mittwoch|donnerstag|freitag|samstag|sonntag)|(?:nächste|nächster|kommende)[ \t\u00A0]+woche|in[ \t\u00A0]+(?<n>[0-9]{1,3}|einem|einer|zwei|drei)[ \t\u00A0]+(?<unit>tagen|tag|wochen|woche)|(?:am[ \t\u00A0]+)?(?<d>[0-9]{1,2})\.(?<m>[0-9]{1,2})\.(?<y>[0-9]{4}|[0-9]{2})?)(?![\p{L}\p{N}])",
        RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex DatePattern();

    [GeneratedRegex(@"[ \t\u00A0]+")]
    private static partial Regex Spaces();

    [GeneratedRegex(@"[ \t\u00A0]+([,;:])")]
    private static partial Regex SpaceBeforeSeparator();

    private static readonly char[] Separators = [' ', ',', ';', ':', '-', '–'];

    /// <summary>
    /// What <paramref name="input"/> says. With <paramref name="previous"/> (the title before an edit) only what is new
    /// counts: a day, priority or recurrence the previous title had too (the same words, case and spacing aside) stays
    /// part of the title, so fixing a typo in "Guten Morgen sagen" does not make it a task for tomorrow.
    /// </summary>
    public static Parsed Parse(string input, DateOnly today, string? previous = null, TimeOnly? now = null, IReadOnlyList<PlaceName>? places = null)
    {
        var known = previous is null ? null : Recognizable(previous, today, places ?? []);
        var (spans, priority, due, recurrence, reminders) = Recognize(input, today, known, now, places ?? []);
        var rest = new System.Text.StringBuilder();
        var at = 0;
        foreach (var s in spans)
        {
            rest.Append(input, at, s.Start - at).Append(' ');
            at = s.End;
        }
        rest.Append(input, at, input.Length - at);
        var title = Clean(rest.ToString());
        // Nothing recognised, or only a day or a priority: the input is the title then, as typed.
        return spans.Count == 0 || title.Length == 0 ? new(Spaces().Replace(input, " ").Trim(), null, null, []) : new(title, priority, due, spans, recurrence, reminders);
    }

    /// <summary>A recognised part by its kind and words, to find it again in an edited title.</summary>
    private static string Key(string input, Span s) => $"{s.Kind}:{Spaces().Replace(input[s.Start..s.End], " ").ToLowerInvariant()}";

    /// <summary>A day by its words without a lead-in: "Montag" and "am Montag" are the same, "nächste Woche" is not.</summary>
    private static string DayKey(Match m) => "Day:" + LeadIn().Replace(Spaces().Replace(m.Value, " ").ToLowerInvariant(), "");

    [GeneratedRegex(@"^(?:am|nächsten|kommenden|diesen) ")]
    private static partial Regex LeadIn();

    /// <summary>Keys of everything that could be recognised in <paramref name="input"/>, not only the first of each kind.</summary>
    private static HashSet<string> Recognizable(string input, DateOnly today, IReadOnlyList<PlaceName> places)
    {
        var keys = new HashSet<string>();
        foreach (Match p in PriorityPattern().Matches(input)) keys.Add(Key(input, new(p.Index, p.Index + p.Length, Kind.Priority)));
        var marked = new List<(int Start, int End)>();
        while (ReminderInput.FindPlace(input, places, marked) is { } p)
        {
            keys.Add(Key(input, new(p.Start, p.End, Kind.Place)));
            marked.Add((p.Start, p.End));
        }
        while (ReminderInput.FindTime(input, marked) is { } t)
        {
            keys.Add(Key(input, new(t.Start, t.End, Kind.Time)));
            marked.Add((t.Start, t.End));
        }
        var taken = new List<(int Start, int End)>();
        while (RecurrenceInput.Find(input, today, taken) is { } found)
        {
            keys.Add(Key(input, new(found.Start, found.End, Kind.Recurrence)));
            taken.Add((found.Start, found.End));
        }
        foreach (Match m in DatePattern().Matches(input))
            if (Day(m, today) is not null) keys.Add(DayKey(m));
        return keys;
    }

    /// <summary>Spans sorted by start; parts whose <see cref="Key"/> is in <paramref name="known"/> stay text.</summary>
    private static (List<Span> Spans, int? Priority, DateOnly? Due, TaskRecurrence? Recurrence, List<TaskReminder> Reminders) Recognize(
        string input, DateOnly today, HashSet<string>? known, TimeOnly? now, IReadOnlyList<PlaceName> places)
    {
        var spans = new List<Span>();
        // Parts the previous title had too: they stay in the title, and nothing inside them counts.
        var kept = new List<(int Start, int End)>();
        bool Old(Span s) => known is not null && known.Contains(Key(input, s));
        bool Overlaps(int start, int end) => spans.Any(s => start < s.End && s.Start < end) || kept.Any(k => start < k.End && k.Start < end);
        int? priority = null;
        foreach (Match p in PriorityPattern().Matches(input))
        {
            var span = new Span(p.Index, p.Index + p.Length, Kind.Priority);
            if (Old(span)) { kept.Add((span.Start, span.End)); continue; }
            priority = p.Groups[1].Value[0] - '0';
            spans.Add(span);
            break;
        }
        // A place ("wenn ich zuhause bin") and a time ("um 15 Uhr") before days and recurrences: their words are no day.
        // One the previous title had too stays text; the search goes on after it.
        var reminders = new List<TaskReminder>();
        ReminderInput.Found? place;
        while ((place = ReminderInput.FindPlace(input, places, [.. spans.Select(s => (s.Start, s.End)), .. kept])) is not null)
        {
            var span = new Span(place.Start, place.End, Kind.Place);
            if (Old(span)) { kept.Add((span.Start, span.End)); continue; }
            spans.Add(span);
            reminders.Add(place.Reminder);
            break;
        }
        ReminderInput.Found? time;
        TimeOnly? at = null;
        while ((time = ReminderInput.FindTime(input, [.. spans.Select(s => (s.Start, s.End)), .. kept])) is not null)
        {
            var span = new Span(time.Start, time.End, Kind.Time);
            if (Old(span)) { kept.Add((span.Start, span.End)); continue; }
            spans.Add(span);
            at = ((DueReminder)time.Reminder).Time;
            break;
        }
        // A recurrence ("jeden Montag") before a single day, whose words it may contain.
        // One the previous title had too stays text; the search goes on after it.
        RecurrenceInput.Found? found;
        while ((found = RecurrenceInput.Find(input, today, [.. spans.Select(s => (s.Start, s.End)), .. kept])) is not null)
        {
            var span = new Span(found.Start, found.End, Kind.Recurrence);
            if (!Old(span)) { spans.Add(span); break; }
            kept.Add((span.Start, span.End));
        }
        DateOnly? due = null;
        foreach (Match m in DatePattern().Matches(input))
        {
            if (Overlaps(m.Index, m.Index + m.Length)) continue;
            if (Day(m, today) is not { } day) continue;
            var span = new Span(m.Index, m.Index + m.Length, Kind.Date);
            if (known is not null && known.Contains(DayKey(m))) continue;
            due = day;
            spans.Add(span);
            break;
        }
        var recurrence = found?.Recurrence;
        // A day of its own ("morgen jeden Montag") is where the recurrence starts, unless it says so itself ("ab …").
        if (recurrence is not null)
        {
            // Only if it still has a first day from there ("übermorgen … täglich bis morgen" keeps its own).
            if (due is { } d && found!.StartingOn(d) is { } fromDay) recurrence = fromDay;
            due = recurrence.Start;
        }
        // A time is a reminder on the task's day; without a day it is today, or tomorrow once that time has passed.
        if (at is { } t)
        {
            due ??= now is { } n && t <= n ? today.AddDays(1) : today;
            reminders.Insert(0, new DueReminder(t));
        }
        spans.Sort((a, b) => a.Start.CompareTo(b.Start));
        return (spans, priority, due, recurrence, reminders);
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
        // Two digits are this century's ("24.12.27"), four are the year itself.
        int? y = m.Groups["y"] is { Success: true } yg ? int.Parse(yg.Value, CultureInfo.InvariantCulture) + (yg.Length == 2 ? 2000 : 0) : null;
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
