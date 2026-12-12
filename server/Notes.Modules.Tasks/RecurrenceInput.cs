using System.Globalization;
using System.Text.RegularExpressions;

namespace Notes.Modules.Tasks;

/// <summary>
/// Recognises a recurrence in the quick entry ("jeden ersten Donnerstag", "alle 2 Wochen montags ab 4.1.", "werktags
/// bis 31.3."), see the rule list in <c>docs/recurring-tasks.md</c>. Used by <see cref="TaskInput"/>; same patterns as the
/// apps' (cases in <c>api/task-recurrence-input-cases.json</c>). Only ASCII digits and spaces (also no-break ones).
/// </summary>
public static class RecurrenceInput
{
    /// <summary>
    /// What was found: [<see cref="Start"/>, <see cref="End"/>) in the input; the recurrence anchored on its first day
    /// (<see cref="TaskRecurrence.Start"/>); whether it had its own start ("ab …", then a day elsewhere in the input is not its start).
    /// </summary>
    public sealed record Found(int Start, int End, TaskRecurrence Recurrence, bool OwnStart)
    {
        internal Func<DateOnly, TaskRecurrence?> Rebuild { get; init; } = _ => null;

        /// <summary>
        /// The same recurrence beginning on <paramref name="day"/> (a day of its own elsewhere in the input, the task's day in
        /// the dialog): "für 3 Wochen" counts from there. Null if it has no day from there; also null with its own start ("ab …").
        /// </summary>
        public TaskRecurrence? StartingOn(DateOnly day) => OwnStart ? null : Rebuild(day);
    }

    private const string S = @"[ \t ]+";
    private const string Before = @"(?<![\p{L}\p{N}])";
    private const string After = @"(?![\p{L}\p{N}])";
    private const string And = @"(?:[ \t ]*,[ \t ]*|[ \t ]+und[ \t ]+)";

    private const string Num = @"(?:[0-9]{1,3}|zwei|drei|vier|fünf|sechs|sieben|acht|neun|zehn|elf|zwölf)";
    private const string Every = @"(?:zweiten|dritten|vierten|fünften|anderen|[0-9]{1,2}\.)";
    /// <summary>A weekday; short forms only capitalised ("Mo", not the word "so").</summary>
    private const string Long = @"(?:montag|dienstag|mittwoch|donnerstag|freitag|samstag|sonntag)";
    private const string Short = @"(?-i:Mo|Di|Mi|Do|Fr|Sa|So)";
    private const string Day = "(?:" + Long + "|" + Short + ")";
    /// <summary>A list of all long or all short weekdays: "Montag und Donnerstag", "Mo, Mi und Fr" (not "Montag und so").</summary>
    private const string Days = "(?:" + Long + "(?:" + And + Long + ")*|" + Short + "(?:" + And + Short + ")*)";
    private const string Adverb = @"(?:montags|dienstags|mittwochs|donnerstags|freitags|samstags|sonntags)";
    private const string Adverbs = Adverb + "(?:" + And + Adverb + ")*";
    private const string Place = @"(?:ersten|zweiten|dritten|vierten|fünften|letzten|vorletzten|[1-5]\.)";
    private const string Month = @"(?:januar|februar|märz|april|mai|juni|juli|august|september|oktober|november|dezember)";
    /// <summary>Days of the month: "15.", "1. und 15." (not a date "24.12.", not "2. Montag").</summary>
    private const string MonthDays = @"[0-9]{1,2}\.(?![0-9])(?:" + And + @"[0-9]{1,2}\.(?![0-9]))*(?!" + S + "(?:" + Day + "|werktag|" + Month + @")" + After + ")";
    private const string Date = @"[0-9]{1,2}\.(?:[0-9]{1,2}\.(?![0-9])|" + S + Month + After + ")";
    private const string OfMonth = "(?:" + S + "(?:im|des|jeden|jedes|eines)" + S + "monats?)";
    private const string InMonth = "(?:" + S + "im" + S + "(?<mon>" + Month + "))";

    private enum Shape { Daily, Workdays, Weekend, Weekly, Weekdays, Monthly, MonthDays, MonthEdge, PlaceDays, PlaceWorkday, Yearly, YearDate, Quarter }

    private static Regex R(string pattern) => new(Before + "(?:" + pattern + ")" + After, RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);

    /// <summary>In this order: of two found at the same place, the longer wins, then the earlier here.</summary>
    private static readonly (Shape Shape, Regex Pattern)[] Patterns =
    [
        (Shape.Daily, R(@"täglich|jeden" + S + "tag|alle" + S + "(?<n>" + Num + ")" + S + "tage|jeden" + S + "(?<o>" + Every + ")" + S + "tag")),
        (Shape.Workdays, R(@"werktags|(?:jeden|an" + S + "jedem)" + S + "werktag|an" + S + "werktagen|montags" + S + "bis" + S + "freitags|(?:jeden" + S + ")?mo[ \t\u00A0]*[-–][ \t\u00A0]*fr")),
        (Shape.Weekend, R(@"(?:jedes|an" + S + "jedem)" + S + "wochenende")),
        (Shape.Weekly, R(@"(?:wöchentlich|jede" + S + "woche|alle" + S + "(?<n>" + Num + ")" + S + "wochen|jede" + S + "(?<o>zweite|dritte|vierte|andere)" + S + "woche|(?<w>zwei|drei|vier)wöchentlich|(?:14|vierzehn)-?tägig)"
            + "(?:" + S + "(?:am" + S + "(?<days>" + Days + ")|(?<adv>" + Adverbs + ")))?")),
        (Shape.Weekdays, R(@"jeden" + S + "(?:(?<o>zweiten|dritten|vierten|anderen)" + S + ")?(?<days>" + Days + ")|(?:immer" + S + ")?(?<adv>" + Adverbs + ")")),
        (Shape.Monthly, R(@"(?:monatlich|jeden" + S + "monat|alle" + S + "(?<n>" + Num + ")" + S + "monate|jeden" + S + "(?<o>zweiten|dritten|anderen)" + S + "monat|(?<w>zwei|drei)monatlich|(?<q>vierteljährlich|quartalsweise)|(?<h>halbjährlich))"
            + "(?:" + S + "am" + S + "(?:(?<md>" + MonthDays + ")|(?<last>letzten(?:" + S + "tag)?|monatsende|monatsletzten)|(?<places>" + Place + "(?:" + And + Place + ")*" + S + Day + ")))?")),
        (Shape.MonthDays, R(@"jeden" + S + "(?<md>" + MonthDays + ")" + OfMonth + "?|am" + S + "(?<md2>" + MonthDays + ")" + OfMonth)),
        (Shape.MonthEdge, R(@"(?:jeden|jedes|zu" + S + "jedem|an" + S + "jedem)" + S + "(?:(?<first>monatsanfang|monatsersten|monatsbeginn)|(?<last>monatsende|monatsletzten|ultimo))|jeden" + S + "(?<edge>letzten|vorletzten)" + S + "tag(?:" + S + "im" + S + "monat|" + S + "des" + S + "monats)?")),
        (Shape.PlaceDays, R(@"jeden" + S + "(?<places>" + Place + "(?:" + And + Place + ")*" + S + Day + "(?:" + And + Place + S + Day + ")*)(?:" + InMonth + "|" + OfMonth + ")?")),
        (Shape.PlaceWorkday, R(@"jeden" + S + "(?<place>" + Place + ")" + S + "werktag(?:" + InMonth + "|" + OfMonth + ")?")),
        (Shape.Yearly, R(@"(?:jährlich|jedes" + S + "jahr|alle" + S + "(?<n>" + Num + ")" + S + "jahre|jedes" + S + "(?<o>zweite|dritte|andere)" + S + "jahr)(?:" + S + "am" + S + "(?<date>" + Date + "))?")),
        (Shape.YearDate, R(@"jeden" + S + "(?<date>" + Date + ")")),
        (Shape.Quarter, R(@"(?:jeden|jedes|zu" + S + "jedem|an" + S + "jedem)" + S + "(?:(?<first>quartalsanfang|quartalsbeginn)|(?<last>quartalsende))")),
    ];

    private static readonly Regex Fixed = new(Before + "fest" + S + @"\z", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);
    private static readonly Regex FromDone = new(@"\G[ \t ]*,?[ \t ]*(?:nach" + S + "(?:der" + S + ")?erledigung|nach" + S + "dem" + S + "(?:abhaken|erledigen)|ab" + S + "erledigung|seit" + S + "dem" + S + "letzten" + S + "mal)" + After, RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);
    private static readonly Regex FromOrUntil = new(@"\G[ \t ]*,?[ \t ]*(?<word>ab|bis)" + S, RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);
    private static readonly Regex UntilLead = new(@"\G(?:(?:zum|einschließlich|inklusive|inkl\.)" + S + ")?", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);
    private const string Year = "[1-9][0-9]{3}";
    private const string NextOne = "(?:nächsten|nächster|kommenden|kommender)";
    /// <summary>The end of a period after "bis": "Ende des Jahres", "Monatsende", "Ende März", "15. März 2027", "Silvester".</summary>
    private static readonly Regex UntilEnd = new(@"\G(?:"
        + "(?<year>jahresende|ende" + S + "(?:des|dieses)" + S + "jahres|ende" + S + "(?:des" + S + ")?(?<ny>" + NextOne + ")" + S + "jahres|ende" + S + "(?<y1>" + Year + "))"
        + "|(?<month>monatsende|ende" + S + "(?:des|dieses)" + S + "monats|ende" + S + "(?:des" + S + ")?(?<nm>" + NextOne + ")" + S + "monats)"
        + "|(?<quarter>quartalsende|ende" + S + "(?:des|dieses)" + S + "quartals)"
        + "|(?<week>ende" + S + "(?:der|dieser)" + S + "woche|ende" + S + "(?:der" + S + ")?(?<nw>" + NextOne + ")" + S + "woche)"
        + "|ende" + S + "(?<mon1>" + Month + ")(?:" + S + "(?<y2>" + Year + "))?"
        + @"|(?<d>[0-9]{1,2})\." + S + "(?<mon2>" + Month + ")(?:" + S + "(?<y3>" + Year + "))?"
        + "|(?<eve>silvester|heiligabend)"
        + ")" + After, RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);
    private static readonly Regex Times = new(@"\G[ \t ]*,?[ \t ]*(?<n>[0-9]{1,3})[ \t ]*(?:mal|×|x)" + After, RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);
    private static readonly Regex For = new(@"\G[ \t ]*,?[ \t ]*für" + S + "(?:(?<n>" + Num + ")" + S + "(?<unit>tage|wochen|monate|jahre)|(?:einen|eine)" + S + "(?<unit>tag|woche|monat|jahr))" + After, RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);

    private static readonly string[] Codes = ["mo", "di", "mi", "do", "fr", "sa", "so"];
    private static readonly string[] Months = ["januar", "februar", "märz", "april", "mai", "juni", "juli", "august", "september", "oktober", "november", "dezember"];
    private const string Workdays = "MO,TU,WE,TH,FR";
    private static readonly string[] Rfc = ["MO", "TU", "WE", "TH", "FR", "SA", "SU"];

    /// <summary>The first recurrence in <paramref name="input"/> that does not overlap <paramref name="taken"/>, or null.</summary>
    public static Found? Find(string input, DateOnly today, IReadOnlyList<(int Start, int End)>? taken = null)
    {
        Match? best = null;
        Shape shape = default;
        foreach (var (s, pattern) in Patterns)
        {
            foreach (Match m in pattern.Matches(input))
            {
                if (taken?.Any(t => m.Index < t.End && t.Start < m.Index + m.Length) == true) continue;
                if (best is null || m.Index < best.Index || m.Index == best.Index && m.Length > best.Length) (best, shape) = (m, s);
                break;
            }
        }
        if (best is null || Rule(shape, best) is not { } rule) return null;

        var start = best.Index;
        var end = best.Index + best.Length;
        bool? done = null;
        if (Fixed.Match(input[..start]) is { Success: true } f) (done, start) = (false, f.Index);
        DateOnly? from = null, until = null;
        int? times = null, untilIndex = null;
        (string Unit, int N)? span = null;
        for (var more = true; more;)
        {
            more = false;
            if (FromDone.Match(input, end) is { Success: true } d) (done, end, more) = (true, end + d.Length, true);
            else if (Times.Match(input, end) is { Success: true } t && times is null && int.Parse(t.Groups["n"].Value, CultureInfo.InvariantCulture) is > 0 and var n)
                (times, end, more) = (n, end + t.Length, true);
            else if (For.Match(input, end) is { Success: true } fo && span is null && until is null)
                (span, end, more) = ((fo.Groups["unit"].Value.ToLowerInvariant(), fo.Groups["n"].Success ? Number(fo.Groups["n"].Value) : 1), end + fo.Length, true);
            else if (FromOrUntil.Match(input, end) is { Success: true } w
                && w.Groups["word"].Value.Equals("ab", StringComparison.OrdinalIgnoreCase) is var isFrom
                && (isFrom ? TaskInput.DayAt(input, end + w.Length, today) : UntilAt(input, end + w.Length, today, from)) is { } day)
            {
                if (isFrom && from is null) from = day.Day;
                else if (!isFrom && until is null && span is null) (until, untilIndex) = (day.Day, end + w.Length);
                else break;
                (end, more) = (day.End, true);
            }
        }

        // An end of a period counts from the own start, also when "ab …" came after it.
        if (untilIndex is { } ui && from is not null) until = UntilAt(input, ui, today, from)?.Day ?? until;

        var text = input[start..end].Trim();
        TaskRecurrence? Build(DateOnly startDay)
        {
            var full = rule;
            var last = until;
            if (span is { } sp)
            {
                try { last = RecurrenceRule.Add(startDay, sp.Unit switch { "tag" or "tage" => RecurrenceFrequency.Daily, "woche" or "wochen" => RecurrenceFrequency.Weekly, "monat" or "monate" => RecurrenceFrequency.Monthly, _ => RecurrenceFrequency.Yearly }, sp.N).AddDays(-1); }
                catch (ArgumentOutOfRangeException) { return null; } // beyond the year 9999
            }
            if (last is { } u) full += ";UNTIL=" + u.ToString("yyyyMMdd", CultureInfo.InvariantCulture);
            if (RecurrenceRule.Parse(full) is not { } parsed) return null;
            // A plain interval counts from the day it was done, unless it has its own start or is said to be fixed.
            var afterDone = parsed.IsPlainInterval && (done ?? from is null);
            var recurrence = new TaskRecurrence(parsed.ToString(), afterDone ? TaskRecurrence.FromDone : TaskRecurrence.FromDue, startDay, times, text).Anchored();
            return recurrence.First() is null ? null : recurrence;
        }
        return Build(from ?? today) is { } found ? new Found(start, end, found, from is not null) { Rebuild = Build } : null;
    }

    /// <summary>
    /// The last day after "bis" at <paramref name="index"/> ("zum 1.1.", "Ende des Jahres", "Ende März", "15. März", or any
    /// day of the quick entry), and where it ends. An end of a period ("Monatsende", "Ende März", "15. März") counts from
    /// <paramref name="from"/> (the recurrence's own start, "ab …") or today; any other day from today.
    /// </summary>
    public static TaskInput.DayMatch? UntilAt(string input, int index, DateOnly today, DateOnly? from = null)
    {
        if (index > input.Length) return null;
        var at = index + UntilLead.Match(input, index).Length;
        if (UntilEnd.Match(input, at) is not { Success: true } m) return TaskInput.DayAt(input, at, today);
        try
        {
            return EndOf(m, from is { } f && f > today ? f : today) is { } day ? new(day, m.Index + m.Length) : null;
        }
        catch (ArgumentOutOfRangeException)
        {
            return null; // beyond the year 9999
        }
    }

    private static DateOnly? EndOf(Match m, DateOnly since)
    {
        int? YearOf(string group) => m.Groups[group].Success ? int.Parse(m.Groups[group].Value, CultureInfo.InvariantCulture) : null;
        int MonthOf(string group) => Array.IndexOf(Months, m.Groups[group].Value.ToLowerInvariant()) + 1;
        static DateOnly LastOf(int year, int month) => new(year, month, DateTime.DaysInMonth(year, month));
        // The day in the given year; without one the next such day from the start on (29 February: up to eight years away).
        DateOnly? On(int month, int day, int? year)
        {
            for (var y = year ?? since.Year; y <= (year ?? Math.Min(since.Year + 8, 9999)); y++)
                if (day >= 1 && day <= DateTime.DaysInMonth(y, month) && new DateOnly(y, month, day) is var date && (year is not null || date >= since)) return date;
            return null;
        }

        if (m.Groups["year"].Success) return LastOf(YearOf("y1") ?? since.Year + (m.Groups["ny"].Success ? 1 : 0), 12);
        if (m.Groups["month"].Success)
        {
            var month = new DateOnly(since.Year, since.Month, 1).AddMonths(m.Groups["nm"].Success ? 1 : 0);
            return LastOf(month.Year, month.Month);
        }
        if (m.Groups["quarter"].Success) return LastOf(since.Year, (since.Month - 1) / 3 * 3 + 3);
        // A week ends on Sunday.
        if (m.Groups["week"].Success) return since.AddDays((7 - (int)since.DayOfWeek) % 7 + (m.Groups["nw"].Success ? 7 : 0));
        if (m.Groups["eve"].Success) return On(12, m.Groups["eve"].Value.Equals("silvester", StringComparison.OrdinalIgnoreCase) ? 31 : 24, null);
        if (m.Groups["mon1"].Success)
        {
            var month = MonthOf("mon1");
            return LastOf(YearOf("y2") ?? (month >= since.Month ? since.Year : since.Year + 1), month);
        }
        return On(MonthOf("mon2"), int.Parse(m.Groups["d"].Value, CultureInfo.InvariantCulture), YearOf("y3"));
    }

    private static int Number(string text) => text.ToLowerInvariant() switch
    {
        "zwei" or "zweite" or "zweiten" or "andere" or "anderen" => 2,
        "drei" or "dritte" or "dritten" => 3,
        "vier" or "vierte" or "vierten" => 4,
        "fünf" or "fünfte" or "fünften" => 5,
        "sechs" => 6, "sieben" => 7, "acht" => 8, "neun" => 9, "zehn" => 10, "elf" => 11, "zwölf" => 12,
        var t => int.Parse(t.TrimEnd('.'), CultureInfo.InvariantCulture),
    };

    private static string Interval(Match m)
    {
        var n = m.Groups["n"].Success ? Number(m.Groups["n"].Value) : m.Groups["o"].Success ? Number(m.Groups["o"].Value) : m.Groups["w"].Success ? Number(m.Groups["w"].Value) : 1;
        return n == 1 ? "" : ";INTERVAL=" + n.ToString(CultureInfo.InvariantCulture);
    }

    private static string Code(string word)
    {
        var w = word.ToLowerInvariant();
        var i = Array.FindIndex(Codes, c => w.StartsWith(c, StringComparison.Ordinal));
        // "so" is Sonntag, "sa" Samstag; "mi" Mittwoch, "mo" Montag; "do" Donnerstag, "di" Dienstag.
        return Rfc[i];
    }

    private static IEnumerable<string> Words(string list) =>
        Regex.Split(list, And, RegexOptions.IgnoreCase | RegexOptions.CultureInvariant).Select(w => w.Trim()).Where(w => w.Length > 0);

    private static int PlaceNumber(string word) => word.ToLowerInvariant() switch
    {
        "ersten" => 1, "zweiten" => 2, "dritten" => 3, "vierten" => 4, "fünften" => 5, "letzten" => -1, "vorletzten" => -2,
        var t => int.Parse(t.TrimEnd('.'), CultureInfo.InvariantCulture),
    };

    /// <summary>"2. und 4. Dienstag" (one weekday for all places) or "1. Mo und 3. Fr" (each its own): 2TU,4TU / 1MO,3FR.</summary>
    private static string Places(string text)
    {
        var tokens = Regex.Split(text.Trim(), And + "|" + S, RegexOptions.IgnoreCase | RegexOptions.CultureInvariant).Where(t => t.Length > 0).ToList();
        var result = new List<string>();
        var open = new List<int>();
        foreach (var t in tokens)
        {
            if (Regex.IsMatch(t, "^" + Place + "$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)) open.Add(PlaceNumber(t));
            else
            {
                result.AddRange(open.Select(p => p.ToString(CultureInfo.InvariantCulture) + Code(t)));
                open.Clear();
            }
        }
        return string.Join(',', result);
    }

    private static (int Day, int Month)? DateOf(string text)
    {
        var parts = Regex.Split(text.Trim(), @"[ \t .]+").Where(p => p.Length > 0).ToArray();
        var day = int.Parse(parts[0], CultureInfo.InvariantCulture);
        var month = int.TryParse(parts[1], CultureInfo.InvariantCulture, out var mo) ? mo : Array.IndexOf(Months, parts[1].ToLowerInvariant()) + 1;
        return month is >= 1 and <= 12 && day >= 1 && day <= DateTime.DaysInMonth(2028, month) ? (day, month) : null;
    }

    private static string? Rule(Shape shape, Match m)
    {
        string MonthPart() => m.Groups["mon"].Success ? ";BYMONTH=" + (Array.IndexOf(Months, m.Groups["mon"].Value.ToLowerInvariant()) + 1).ToString(CultureInfo.InvariantCulture) : "";
        string Frequency() => m.Groups["mon"].Success ? "YEARLY" : "MONTHLY";
        switch (shape)
        {
            case Shape.Daily:
                return "FREQ=DAILY" + Interval(m);
            case Shape.Workdays:
                return "FREQ=WEEKLY;BYDAY=" + Workdays;
            case Shape.Weekend:
                return "FREQ=WEEKLY;BYDAY=SA";
            case Shape.Weekly:
            case Shape.Weekdays:
                var interval = m.Groups["o"].Success || m.Groups["n"].Success || m.Groups["w"].Success ? Interval(m)
                    : m.Value.Contains("14", StringComparison.Ordinal) || m.Value.Contains("vierzehn", StringComparison.OrdinalIgnoreCase) ? ";INTERVAL=2" : "";
                var list = m.Groups["days"].Success ? m.Groups["days"].Value : m.Groups["adv"].Success ? m.Groups["adv"].Value : null;
                return "FREQ=WEEKLY" + interval + (list is null ? "" : ";BYDAY=" + string.Join(',', Words(list).Select(Code)));
            case Shape.Monthly:
                var every = m.Groups["q"].Success ? ";INTERVAL=3" : m.Groups["h"].Success ? ";INTERVAL=6" : Interval(m);
                if (m.Groups["md"].Success) return "FREQ=MONTHLY" + every + ";BYMONTHDAY=" + string.Join(',', Words(m.Groups["md"].Value).Select(w => w.TrimEnd('.')));
                if (m.Groups["last"].Success) return "FREQ=MONTHLY" + every + ";BYMONTHDAY=-1";
                if (m.Groups["places"].Success) return "FREQ=MONTHLY" + every + ";BYDAY=" + Places(m.Groups["places"].Value);
                return "FREQ=MONTHLY" + every;
            case Shape.MonthDays:
                return "FREQ=MONTHLY;BYMONTHDAY=" + string.Join(',', Words((m.Groups["md"].Success ? m.Groups["md"] : m.Groups["md2"]).Value).Select(w => w.TrimEnd('.')));
            case Shape.MonthEdge:
                return "FREQ=MONTHLY;BYMONTHDAY=" + (m.Groups["first"].Success ? "1" : m.Groups["edge"].Value.Equals("vorletzten", StringComparison.OrdinalIgnoreCase) ? "-2" : "-1");
            case Shape.PlaceDays:
                return "FREQ=" + Frequency() + MonthPart() + ";BYDAY=" + Places(m.Groups["places"].Value);
            case Shape.PlaceWorkday:
                return "FREQ=" + Frequency() + MonthPart() + ";BYDAY=" + Workdays + ";BYSETPOS=" + PlaceNumber(m.Groups["place"].Value).ToString(CultureInfo.InvariantCulture);
            case Shape.Yearly:
                if (!m.Groups["date"].Success) return "FREQ=YEARLY" + Interval(m);
                return DateOf(m.Groups["date"].Value) is { } yd ? $"FREQ=YEARLY{Interval(m)};BYMONTH={yd.Month};BYMONTHDAY={yd.Day}" : null;
            case Shape.YearDate:
                return DateOf(m.Groups["date"].Value) is { } d ? $"FREQ=YEARLY;BYMONTH={d.Month};BYMONTHDAY={d.Day}" : null;
            default:
                return m.Groups["first"].Success ? "FREQ=YEARLY;BYMONTH=1,4,7,10;BYMONTHDAY=1" : "FREQ=YEARLY;BYMONTH=3,6,9,12;BYMONTHDAY=-1";
        }
    }
}
