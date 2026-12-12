using System.Globalization;
using System.Text;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace Notes.Modules.Tasks;

public enum RecurrenceFrequency { Daily, Weekly, Monthly, Yearly }

/// <summary>A weekday of <c>BYDAY</c>, with its place in the month (1 = first, −1 = last) or none (every such day).</summary>
public readonly record struct RecurrenceWeekday(int? Ordinal, DayOfWeek Day);

/// <summary>
/// The subset of an iCalendar RRULE (RFC 5545) that tasks understand; see <c>docs/recurring-tasks.md</c>. Same rules as
/// the apps' <c>RecurrenceRule</c> (shared cases in <c>api/recurrence-cases.json</c>). Deliberately unlike RFC 5545, a
/// day of the month that a month does not have falls on its last day instead of being skipped.
/// </summary>
public sealed partial class RecurrenceRule
{
    public RecurrenceFrequency Frequency { get; }
    public int Interval { get; }
    public IReadOnlyList<RecurrenceWeekday> ByDay { get; }
    public IReadOnlyList<int> ByMonthDay { get; }
    public IReadOnlyList<int> ByMonth { get; }
    public IReadOnlyList<int> BySetPos { get; }
    public DateOnly? Until { get; }

    /// <summary>At most this many periods are looked at for a next day (a rule whose days are rare, like a fifth Monday).</summary>
    private const int MaxPeriods = 1000;

    public const int MaxLength = 500;

    private RecurrenceRule(RecurrenceFrequency frequency, int interval, IReadOnlyList<RecurrenceWeekday> byDay, IReadOnlyList<int> byMonthDay,
        IReadOnlyList<int> byMonth, IReadOnlyList<int> bySetPos, DateOnly? until)
    {
        (Frequency, Interval, ByDay, ByMonthDay, ByMonth, BySetPos, Until) = (frequency, interval, byDay, byMonthDay, byMonth, bySetPos, until);
    }

    /// <summary>Only an interval ("jede Woche"), no day it is anchored to: the only kind that may count from the day it was done.</summary>
    public bool IsPlainInterval => ByDay.Count == 0 && ByMonthDay.Count == 0 && ByMonth.Count == 0 && BySetPos.Count == 0;

    /// <summary>The same rule ending on <paramref name="until"/> (null = no end).</summary>
    public RecurrenceRule WithUntil(DateOnly? until) => new(Frequency, Interval, ByDay, ByMonthDay, ByMonth, BySetPos, until);

    [GeneratedRegex(@"^[A-Za-z][A-Za-z-]*=[^;=]+(;[A-Za-z][A-Za-z-]*=[^;=]+)*$")]
    private static partial Regex WellFormedPattern();

    [GeneratedRegex(@"^([+-]?[0-9]{1,2})?(MO|TU|WE|TH|FR|SA|SU)$")]
    private static partial Regex WeekdayPattern();

    /// <summary>
    /// <c>KEY=VALUE;…</c>, whether understood or not: what the sync accepts (a newer version's rule is kept as it is).
    /// </summary>
    public static bool IsWellFormed(string? rule) => rule is { Length: > 0 and <= MaxLength } && WellFormedPattern().IsMatch(rule);

    private static readonly string[] Codes = ["SU", "MO", "TU", "WE", "TH", "FR", "SA"];

    /// <summary>Monday = 0 … Sunday = 6 (weeks start on Monday).</summary>
    private static int MondayIndex(DayOfWeek day) => ((int)day + 6) % 7;

    /// <summary>The rule, if this version understands it (null otherwise), already normalised.</summary>
    public static RecurrenceRule? Parse(string? rule)
    {
        if (!IsWellFormed(rule)) return null;
        var parts = new Dictionary<string, string>();
        foreach (var part in rule!.Split(';'))
        {
            var eq = part.IndexOf('=');
            if (!parts.TryAdd(part[..eq].ToUpperInvariant(), part[(eq + 1)..].ToUpperInvariant())) return null;
        }
        RecurrenceFrequency frequency;
        switch (parts.GetValueOrDefault("FREQ"))
        {
            case "DAILY": frequency = RecurrenceFrequency.Daily; break;
            case "WEEKLY": frequency = RecurrenceFrequency.Weekly; break;
            case "MONTHLY": frequency = RecurrenceFrequency.Monthly; break;
            case "YEARLY": frequency = RecurrenceFrequency.Yearly; break;
            default: return null;
        }
        var interval = 1;
        List<RecurrenceWeekday> byDay = [];
        List<int> byMonthDay = [], byMonth = [], bySetPos = [];
        DateOnly? until = null;
        foreach (var (key, value) in parts)
        {
            switch (key)
            {
                case "FREQ": break;
                case "WKST": if (value != "MO") return null; break;
                case "INTERVAL":
                    if (!int.TryParse(value, NumberStyles.None, CultureInfo.InvariantCulture, out interval) || interval is < 1 or > 999) return null;
                    break;
                case "BYDAY":
                    foreach (var item in value.Split(','))
                    {
                        var m = WeekdayPattern().Match(item);
                        if (!m.Success) return null;
                        int? ordinal = m.Groups[1].Success ? int.Parse(m.Groups[1].Value, NumberStyles.AllowLeadingSign, CultureInfo.InvariantCulture) : null;
                        if (ordinal is 0 or < -5 or > 5) return null;
                        byDay.Add(new(ordinal, (DayOfWeek)Array.IndexOf(Codes, m.Groups[2].Value)));
                    }
                    break;
                case "BYMONTHDAY": if (!Numbers(value, 31, allowNegative: true, byMonthDay)) return null; break;
                case "BYMONTH": if (!Numbers(value, 12, allowNegative: false, byMonth)) return null; break;
                case "BYSETPOS": if (!Numbers(value, 31, allowNegative: true, bySetPos)) return null; break;
                case "UNTIL":
                    if (value.Length < 8 || !DateOnly.TryParseExact(value[..8], "yyyyMMdd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var u)
                        || value.Length > 8 && !TimePattern().IsMatch(value[8..])) return null;
                    until = u;
                    break;
                default: return null; // COUNT, BYWEEKNO, BYYEARDAY, BYHOUR, …: not this version's
            }
        }

        var ordinals = byDay.Any(d => d.Ordinal is not null);
        var plainDays = byDay.Count > 0 && !ordinals;
        // "werktags" as FREQ=DAILY;BYDAY=MO,…,FR (as an AI likes to write it) is the weekly rule.
        if (frequency == RecurrenceFrequency.Daily && interval == 1 && plainDays && byMonthDay.Count == 0 && byMonth.Count == 0 && bySetPos.Count == 0)
            frequency = RecurrenceFrequency.Weekly;
        // "the first Thursday" as BYDAY=TH;BYSETPOS=1 is BYDAY=1TH.
        if (frequency is RecurrenceFrequency.Monthly or RecurrenceFrequency.Yearly && plainDays && byDay.Count == 1 && bySetPos.Count == 1 && bySetPos[0] is >= -5 and <= 5)
        {
            byDay = [new(bySetPos[0], byDay[0].Day)];
            bySetPos = [];
            (ordinals, plainDays) = (true, false);
        }
        if (ordinals && byDay.Any(d => d.Ordinal is null)) return null;
        var valid = frequency switch
        {
            RecurrenceFrequency.Daily => byDay.Count == 0 && byMonthDay.Count == 0 && byMonth.Count == 0 && bySetPos.Count == 0,
            RecurrenceFrequency.Weekly => !ordinals && byMonthDay.Count == 0 && byMonth.Count == 0 && bySetPos.Count == 0,
            // Either days of the month or weekdays; weekdays need a place (1TH) or BYSETPOS (the first of MO–FR).
            RecurrenceFrequency.Monthly => byMonth.Count == 0 && !(byDay.Count > 0 && byMonthDay.Count > 0)
                && (bySetPos.Count == 0 ? !plainDays : plainDays),
            // As monthly, within the months of BYMONTH (needed for weekdays and days of the month).
            _ => !(byDay.Count > 0 && byMonthDay.Count > 0) && (bySetPos.Count == 0 ? !plainDays : plainDays)
                && (byDay.Count == 0 && byMonthDay.Count == 0 || byMonth.Count > 0),
        };
        if (!valid) return null;
        return new RecurrenceRule(frequency, interval,
            byDay.Distinct().OrderBy(d => OrderKey(d.Ordinal ?? 0)).ThenBy(d => MondayIndex(d.Day)).ToList(),
            byMonthDay.Distinct().OrderBy(OrderKey).ToList(),
            byMonth.Distinct().Order().ToList(),
            bySetPos.Distinct().OrderBy(OrderKey).ToList(),
            until);
    }

    [GeneratedRegex(@"^T[0-9]{6}Z?$")]
    private static partial Regex TimePattern();

    /// <summary>Positive ascending, then negative from the furthest from the end (−2 before −1).</summary>
    private static int OrderKey(int n) => n > 0 ? n : 100 + n;

    private static bool Numbers(string value, int max, bool allowNegative, List<int> into)
    {
        foreach (var item in value.Split(','))
        {
            if (!int.TryParse(item, NumberStyles.AllowLeadingSign, CultureInfo.InvariantCulture, out var n) || n == 0 || n > max || n < (allowNegative ? -max : 1))
                return false;
            into.Add(n);
        }
        return true;
    }

    private static string Invariant(int n) => n.ToString(CultureInfo.InvariantCulture);

    /// <summary>Normalised: fixed order of the parts, upper case, INTERVAL only when not 1, no WKST.</summary>
    public override string ToString()
    {
        var s = new StringBuilder("FREQ=").Append(Frequency.ToString().ToUpperInvariant());
        if (Interval != 1) s.Append(";INTERVAL=").Append(Interval.ToString(CultureInfo.InvariantCulture));
        if (ByMonth.Count > 0) s.Append(";BYMONTH=").AppendJoin(',', ByMonth.Select(Invariant));
        if (ByMonthDay.Count > 0) s.Append(";BYMONTHDAY=").AppendJoin(',', ByMonthDay.Select(Invariant));
        if (ByDay.Count > 0) s.Append(";BYDAY=").AppendJoin(',', ByDay.Select(d => (d.Ordinal is { } o ? Invariant(o) : "") + Codes[(int)d.Day]));
        if (BySetPos.Count > 0) s.Append(";BYSETPOS=").AppendJoin(',', BySetPos.Select(Invariant));
        if (Until is { } u) s.Append(";UNTIL=").Append(u.ToString("yyyyMMdd", CultureInfo.InvariantCulture));
        return s.ToString();
    }

    /// <summary>The first day of the rule anchored on <paramref name="start"/> that is after <paramref name="after"/> (and not before start, not after UNTIL).</summary>
    public DateOnly? After(DateOnly start, DateOnly after)
    {
        var periods = Frequency switch
        {
            RecurrenceFrequency.Daily => after.DayNumber - start.DayNumber,
            RecurrenceFrequency.Weekly => (WeekOf(after).DayNumber - WeekOf(start).DayNumber) / 7,
            RecurrenceFrequency.Monthly => after.Year * 12 + after.Month - (start.Year * 12 + start.Month),
            _ => after.Year - start.Year,
        };
        var first = Math.Max(0, periods / Interval);
        try
        {
            for (var i = 0; i < MaxPeriods; i++)
            {
                foreach (var day in Candidates(start, (first + i) * Interval))
                {
                    if (Until is { } u && day > u) return null;
                    if (day >= start && day > after) return day;
                }
            }
        }
        catch (ArgumentOutOfRangeException)
        {
            // beyond the year 9999
        }
        return null;
    }

    /// <summary>
    /// The first day from <paramref name="start"/> on, whatever the interval ("jeden zweiten Montag" made on a Thursday: the
    /// coming Monday). A new recurrence is anchored on it.
    /// </summary>
    public DateOnly? FirstFrom(DateOnly start) => start == DateOnly.MinValue ? null
        : new RecurrenceRule(Frequency, 1, ByDay, ByMonthDay, ByMonth, BySetPos, Until).After(start, start.AddDays(-1));

    private static DateOnly WeekOf(DateOnly day) => day.AddDays(-MondayIndex(day.DayOfWeek));

    /// <summary>The days of the <paramref name="period"/>-th period after the one of <paramref name="start"/>, ascending.</summary>
    private IEnumerable<DateOnly> Candidates(DateOnly start, int period)
    {
        switch (Frequency)
        {
            case RecurrenceFrequency.Daily:
                return [start.AddDays(period)];
            case RecurrenceFrequency.Weekly:
                var week = WeekOf(start).AddDays(7 * period);
                return ByDay.Count == 0 ? [week.AddDays(MondayIndex(start.DayOfWeek))] : ByDay.Select(d => week.AddDays(MondayIndex(d.Day))).Order().ToList();
            case RecurrenceFrequency.Monthly:
                var month = new DateOnly(start.Year, start.Month, 1).AddMonths(period);
                return SetPos(InMonth(month.Year, month.Month, start.Day));
            default:
                var year = start.Year + period;
                if (year > 9999) return [];
                return SetPos((ByMonth.Count == 0 ? [start.Month] : ByMonth).SelectMany(m => InMonth(year, m, start.Day)).Distinct().Order().ToList());
        }
    }

    private List<DateOnly> InMonth(int year, int month, int startDay)
    {
        var days = DateTime.DaysInMonth(year, month);
        IEnumerable<int> result;
        if (ByMonthDay.Count > 0) result = ByMonthDay.Select(d => d > 0 ? Math.Min(d, days) : Math.Max(1, days + d + 1));
        else if (ByDay.Count > 0)
        {
            var first = (int)new DateOnly(year, month, 1).DayOfWeek;
            result = ByDay.SelectMany(d =>
            {
                var firstOf = 1 + ((int)d.Day - first + 7) % 7;
                var all = Enumerable.Range(0, 5).Select(i => firstOf + 7 * i).Where(x => x <= days).ToList();
                if (d.Ordinal is not { } n) return all;
                var i = n > 0 ? n - 1 : all.Count + n;
                return i >= 0 && i < all.Count ? [all[i]] : (IEnumerable<int>)[];
            });
        }
        else result = [Math.Min(startDay, days)];
        return result.Distinct().Order().Select(d => new DateOnly(year, month, d)).ToList();
    }

    private List<DateOnly> SetPos(List<DateOnly> days)
    {
        if (BySetPos.Count == 0) return days;
        return BySetPos.Select(p => p > 0 ? p <= days.Count ? days[p - 1] : (DateOnly?)null : -p <= days.Count ? days[days.Count + p] : null)
            .OfType<DateOnly>().Distinct().Order().ToList();
    }

    /// <summary><paramref name="day"/> plus <paramref name="count"/> of the frequency's units (a month's day that does not exist: its last).</summary>
    public static DateOnly Add(DateOnly day, RecurrenceFrequency frequency, int count) => frequency switch
    {
        RecurrenceFrequency.Daily => day.AddDays(count),
        RecurrenceFrequency.Weekly => day.AddDays(7 * count),
        RecurrenceFrequency.Monthly => day.AddMonths(count),
        _ => day.AddYears(count),
    };
}

/// <summary>
/// The <c>recurrence</c> of a task (<see cref="TaskItem.RecurrenceJson"/>): an RRULE (<see cref="RecurrenceRule"/>), whether
/// the next day counts from the rule's days (<c>due</c>) or from the day it was done (<c>done</c>, only for a plain
/// interval), the day it is anchored on, how many times are left (null = no limit) and the words it was recognised from.
/// </summary>
public sealed record TaskRecurrence(string Rule, string From, DateOnly Start, int? Remaining = null, string? Input = null)
{
    public const string FromDue = "due";
    public const string FromDone = "done";

    public const int MaxInputLength = 200;

    /// <summary>The rule if this version understands it (and <see cref="From"/>).</summary>
    public RecurrenceRule? Understood => From is FromDue or FromDone ? RecurrenceRule.Parse(Rule) : null;

    /// <summary>Counts from the day it was done: only a plain interval does.</summary>
    public bool AfterDone => From == FromDone && Understood is { IsPlainInterval: true };

    /// <summary>
    /// The day after ticking it off on <paramref name="today"/> while planned for <paramref name="due"/>; null when it ends
    /// (UNTIL passed, no time left) or the rule is not understood: then ticking off is done for good.
    /// A missed day is not made up: from a fixed rule, the first day after both the planned day and today.
    /// </summary>
    public DateOnly? Next(DateOnly? due, DateOnly today)
    {
        if (Understood is not { } rule || Remaining is <= 1) return null;
        if (AfterDone)
        {
            DateOnly next;
            try { next = RecurrenceRule.Add(today, rule.Frequency, rule.Interval); }
            catch (ArgumentOutOfRangeException) { return null; } // beyond the year 9999
            return rule.Until is { } u && next > u ? null : next;
        }
        return rule.After(Start, due is { } d && d > today ? d : today);
    }

    /// <summary>The next day when skipping this one: as <see cref="Next"/>, but it costs none of the times left.</summary>
    public DateOnly? NextSkipping(DateOnly? due, DateOnly today) => (this with { Remaining = null }).Next(due, today);

    /// <summary>Two <c>recurrence</c> JSONs mean the same (key order aside).</summary>
    public static bool SameJson(string? a, string? b) =>
        a == b || a is not null && b is not null && JsonNode.DeepEquals(JsonNode.Parse(a), JsonNode.Parse(b));

    /// <summary>The first day: <see cref="Start"/> for a plain interval counted from done, else the rule's first day from it on.</summary>
    public DateOnly? First() => AfterDone ? (Understood!.Until is { } u && Start > u ? null : Start) : Understood?.FirstFrom(Start);

    /// <summary>A new recurrence made on <see cref="Start"/>: anchored on its first day (unchanged if it has none).</summary>
    public TaskRecurrence Anchored() => First() is { } first ? this with { Start = first } : this;

    /// <summary>
    /// The same recurrence ending on <paramref name="until"/> (null = no end); unchanged if the rule is not understood.
    /// The words it was recognised from stay only if they name no end (one set here does not count).
    /// </summary>
    public TaskRecurrence WithUntil(DateOnly? until) => Understood is { } rule
        ? this with { Rule = rule.WithUntil(until).ToString(), Input = rule.Until is null || WordsNameNoEnd() ? Input : null }
        : this;

    private bool WordsNameNoEnd() => Input is not null && RecurrenceInput.Find(Input, Start) is { Start: 0 } found && found.End == Input.Length
        && found.Recurrence.Understood is { Until: null };

    /// <summary>The next <paramref name="count"/> days after <paramref name="due"/> as if done each time on its day (dialog preview).</summary>
    public IReadOnlyList<DateOnly> Preview(DateOnly due, int count)
    {
        var days = new List<DateOnly>();
        var r = this;
        var day = due;
        while (days.Count < count && r.Next(day, day) is { } next)
        {
            days.Add(next);
            day = next;
            if (r.Remaining is { } n) r = r with { Remaining = n - 1 };
        }
        return days;
    }

    /// <summary>
    /// From the JSON of <c>recurrence</c>; null if it is not an object of this shape (then it is not used here). Unknown
    /// fields are kept by <see cref="TaskItem.RecurrenceJson"/>, not here.
    /// </summary>
    public static TaskRecurrence? FromJson(JsonNode? node)
    {
        if (node is not JsonObject o) return null;
        try
        {
            if (o["rule"]?.GetValue<string>() is not { } rule || o["from"]?.GetValue<string>() is not { } from
                || !DateOnly.TryParseExact(o["start"]?.GetValue<string>(), "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var start))
                return null;
            var remaining = o["remaining"] is { } r ? (int?)r.GetValue<int>() : null;
            return new TaskRecurrence(rule, from, start, remaining, o["input"]?.GetValue<string>());
        }
        catch (Exception e) when (e is InvalidOperationException or FormatException)
        {
            return null;
        }
    }

    public static TaskRecurrence? FromJson(string? json) => json is null ? null : FromJson(JsonNode.Parse(json));

    /// <summary>Writes the known fields into <paramref name="into"/> (keeping others); null fields are left out.</summary>
    public JsonObject ToJson(JsonObject? into = null)
    {
        var o = into ?? [];
        o["rule"] = Rule;
        o["from"] = From;
        o["start"] = Start.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
        if (Remaining is { } n) o["remaining"] = n; else o.Remove("remaining");
        if (Input is not null) o["input"] = Input; else o.Remove("input");
        return o;
    }

    /// <summary>"Jeden 1. Donnerstag", "1 Woche nach Erledigung", "Werktags, bis 31.03.2027, noch 3×"; same as the apps.</summary>
    public string Label() => RecurrenceLabel.Of(this);
}

/// <summary>How a recurrence reads (German). Same texts as the apps' (cases in <c>api/recurrence-cases.json</c>).</summary>
public static class RecurrenceLabel
{
    private static readonly string[] Names = ["Sonntag", "Montag", "Dienstag", "Mittwoch", "Donnerstag", "Freitag", "Samstag"];
    private static readonly string[] Short = ["So", "Mo", "Di", "Mi", "Do", "Fr", "Sa"];
    private static readonly string[] Months = ["Januar", "Februar", "März", "April", "Mai", "Juni", "Juli", "August", "September", "Oktober", "November", "Dezember"];

    private static readonly DayOfWeek[] Workdays = [DayOfWeek.Monday, DayOfWeek.Tuesday, DayOfWeek.Wednesday, DayOfWeek.Thursday, DayOfWeek.Friday];

    public const string Unknown = "Wiederholung (unbekannt)";

    public static string Of(TaskRecurrence r)
    {
        if (r.Understood is not { } rule) return Unknown;
        var text = r.AfterDone ? AfterDone(rule) : Fixed(rule, r.Start);
        if (rule.Until is { } u) text += ", bis " + u.ToString("dd.MM.yyyy", CultureInfo.InvariantCulture);
        if (r.Remaining is { } n) text += $", noch {n}×";
        return text;
    }

    private static string AfterDone(RecurrenceRule rule)
    {
        var n = rule.Interval;
        var unit = rule.Frequency switch
        {
            RecurrenceFrequency.Daily => n == 1 ? "Tag" : "Tage",
            RecurrenceFrequency.Weekly => n == 1 ? "Woche" : "Wochen",
            RecurrenceFrequency.Monthly => n == 1 ? "Monat" : "Monate",
            _ => n == 1 ? "Jahr" : "Jahre",
        };
        return $"{n} {unit} nach Erledigung";
    }

    private static string Every(RecurrenceRule rule) => (rule.Frequency, rule.Interval) switch
    {
        (RecurrenceFrequency.Daily, 1) => "Jeden Tag",
        (RecurrenceFrequency.Weekly, 1) => "Jede Woche",
        (RecurrenceFrequency.Monthly, 1) => "Jeden Monat",
        (RecurrenceFrequency.Yearly, 1) => "Jedes Jahr",
        (RecurrenceFrequency.Daily, var n) => $"Alle {n} Tage",
        (RecurrenceFrequency.Weekly, var n) => $"Alle {n} Wochen",
        (RecurrenceFrequency.Monthly, var n) => $"Alle {n} Monate",
        (_, var n) => $"Alle {n} Jahre",
    };

    private static string Fixed(RecurrenceRule rule, DateOnly start)
    {
        var one = rule.Interval == 1;
        switch (rule.Frequency)
        {
            case RecurrenceFrequency.Daily:
                return Every(rule);
            case RecurrenceFrequency.Weekly:
                if (rule.ByDay.Count == 0) return Every(rule);
                var days = rule.ByDay.Select(d => d.Day).ToList();
                if (days.SequenceEqual(Workdays)) return one ? "Werktags" : Every(rule) + " werktags";
                var which = days.Count == 1 ? Names[(int)days[0]] : Join(days.Select(d => Short[(int)d]));
                return one ? "Jeden " + which : Every(rule) + " am " + which;
            case RecurrenceFrequency.Monthly:
                var inMonth = InMonth(rule, start.Day);
                return one ? "Jeden " + inMonth + MonthSuffix(rule) : Every(rule) + " am " + inMonth + MonthSuffix(rule);
            default:
                var months = rule.ByMonth.Count == 0 ? [start.Month] : rule.ByMonth;
                if (rule.ByDay.Count == 0 && rule.BySetPos.Count == 0)
                {
                    var monthDays = rule.ByMonthDay.Count == 0 ? [start.Day] : rule.ByMonthDay;
                    if (monthDays.Count == 1 && monthDays[0] == 1 && months.SequenceEqual([1, 4, 7, 10])) return one ? "Jeden Quartalsanfang" : Every(rule) + " am Quartalsanfang";
                    if (monthDays.Count == 1 && monthDays[0] == -1 && months.SequenceEqual([3, 6, 9, 12])) return one ? "Jedes Quartalsende" : Every(rule) + " am Quartalsende";
                    if (monthDays.Count == 1 && monthDays[0] > 0 && months.Count == 1)
                        return Every(rule) + $" am {monthDays[0]:00}.{months[0]:00}.";
                }
                return Every(rule) + " am " + InMonth(rule, start.Day) + " im " + Join(months.Select(m => Months[m - 1]));
        }
    }

    /// <summary>"im Monat" after a day counted from the end or a workday ("Jeden letzten Tag im Monat").</summary>
    private static string MonthSuffix(RecurrenceRule rule) =>
        rule.ByMonthDay.Any(d => d < 0) || rule.BySetPos.Count > 0 ? " im Monat" : "";

    /// <summary>The day(s) within a month: "15.", "1. und 15.", "letzten Tag", "1. Donnerstag", "letzten Werktag".</summary>
    private static string InMonth(RecurrenceRule rule, int startDay)
    {
        if (rule.BySetPos.Count > 0)
        {
            var days = rule.ByDay.Select(d => d.Day).ToList();
            var what = days.SequenceEqual(Workdays) ? "Werktag" : days.Count == 1 ? Names[(int)days[0]] : Join(days.Select(d => Short[(int)d])) + "-Tag";
            return Join(rule.BySetPos.Select(Ordinal)) + " " + what;
        }
        if (rule.ByDay.Count > 0)
        {
            // "2. und 4. Dienstag" when all are the same weekday, else "1. Mo und 3. Fr".
            if (rule.ByDay.Select(d => d.Day).Distinct().Count() == 1)
                return Join(rule.ByDay.Select(d => Ordinal(d.Ordinal!.Value))) + " " + Names[(int)rule.ByDay[0].Day];
            return Join(rule.ByDay.Select(d => Ordinal(d.Ordinal!.Value) + " " + Short[(int)d.Day]));
        }
        var monthDays = rule.ByMonthDay.Count == 0 ? [startDay] : rule.ByMonthDay;
        var text = Join(monthDays.Select(Ordinal));
        return monthDays.Any(d => d < 0) ? text + " Tag" : text;
    }

    /// <summary>"1.", "letzten", "vorletzten", "drittletzten", "6.-letzten".</summary>
    private static string Ordinal(int n) => n switch
    {
        > 0 => $"{n}.",
        -1 => "letzten",
        -2 => "vorletzten",
        -3 => "drittletzten",
        -4 => "viertletzten",
        -5 => "fünftletzten",
        _ => $"{-n}.-letzten",
    };

    private static string Join(IEnumerable<string> items)
    {
        var list = items.ToList();
        return list.Count <= 1 ? string.Concat(list) : string.Join(", ", list.Take(list.Count - 1)) + " und " + list[^1];
    }
}
