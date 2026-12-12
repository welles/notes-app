using System.Collections.Concurrent;
using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Threading.Channels;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;
using Notes.Core.Ai;
using Notes.Core.Data;
using Notes.Core.Events;
using Notes.Core.Sync;

namespace Notes.Modules.Tasks;

/// <summary>
/// Reads the quick entry of new tasks once more with the AI (<see cref="TaskItem.InputPending"/>): fixes typos in the
/// title and takes out what <see cref="TaskInput"/> missed or got wrong (day, priority). Only while the input is still
/// pending: a change of title, priority or day by the user ends that. Without AI the flag is just cleared.
/// </summary>
public sealed class TaskInputReader(
    IDbContextFactory<NotesDbContext> dbFactory,
    SyncService sync,
    IStructuredAi ai,
    TaskCalendar calendar,
    TimeProvider time,
    ILogger<TaskInputReader> log)
{
    /// <summary>
    /// Waits before asking again about an input the AI could not answer for, by questions asked so far: an outage of a
    /// few hours does not end the wait yet.
    /// </summary>
    private static readonly TimeSpan[] Retries = [TimeSpan.FromMinutes(10), TimeSpan.FromHours(1), TimeSpan.FromHours(6)];

    /// <summary>How long to wait after <paramref name="asked"/> questions without an answer.</summary>
    public static TimeSpan RetryAfter(int asked) => Retries[Math.Clamp(asked - 1, 0, Retries.Length - 1)];

    /// <summary>After this many questions without an answer the input stops waiting (no endless paid retries).</summary>
    public const int MaxAttempts = 4;

    private readonly ConcurrentDictionary<Guid, (DateTime Last, int Count)> _asked = new();
    private readonly SemaphoreSlim _running = new(1, 1);

    internal const string Instructions = """
        Du liest Aufgaben, die jemand schnell in eine Zeile getippt hat (Deutsch), und machst daraus die Aufgabe.
        Du bekommst den Tag, an dem sie getippt wurde, mit Wochentag, und die Eingabe.
        - title: die Aufgabe selbst, ohne Angaben zum Tag und zur Priorität. Tippfehler und offensichtlich falsche
          Groß-/Kleinschreibung korrigieren, sonst nichts umformulieren, nichts ergänzen, keine Satzzeichen am Ende.
        - dueDate: der Tag, für den sie geplant ist, als yyyy-MM-dd, nur wenn die Eingabe einen nennt (heute, morgen,
          übermorgen, ein Wochentag = der nächste solche Tag nach dem Eingabetag, nächste Woche = deren Montag,
          in 3 Tagen, am 24.12. = der nächste 24.12. ab dem Eingabetag, Ende des Monats, …); sonst leer. Wörter wie
          "Morgen" in "Guten Morgen sagen" oder "Heute-Show" sind kein Tag.
        - priority: "1", "2" oder "3", nur wenn die Eingabe eine nennt (P1–P3, "Priorität 1", "dringend" = "1",
          "wichtig" = "2"); sonst "none".
        - recurrenceRule: nur wenn die Eingabe ausdrücklich eine Wiederholung nennt ("jeden Montag", "alle 2 Wochen",
          "monatlich am 15.", "jeden letzten Werktag", "jedes Jahr am 3. März", …): eine iCalendar-RRULE ohne DTSTART, nur mit
          FREQ (DAILY, WEEKLY, MONTHLY, YEARLY), INTERVAL, BYDAY (bei MONTHLY/YEARLY auch mit Platz: 1TH, -1FR), BYMONTHDAY
          (-1 = letzter Tag), BYMONTH, BYSETPOS, UNTIL (yyyyMMdd) und COUNT (wie oft insgesamt). Werktags =
          FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR, jedes Wochenende = FREQ=WEEKLY;BYDAY=SA, jeden zweiten Montag =
          FREQ=WEEKLY;INTERVAL=2;BYDAY=MO, jeden zweiten Montag im Monat = FREQ=MONTHLY;BYDAY=2MO. "bis 31.3.", "bis zum 1.1.", "bis Ende des Jahres", "bis Ende März" und "für 3 Wochen" = UNTIL
          (der letzte Tag, einschließlich; ein Tag ohne Jahr ist der nächste ab dem Eingabetag), "5 mal" = COUNT=5. Uhrzeiten, Feiertage und
          mehrmals am Tag gibt es nicht. Ohne Wiederholung leer. Ihre Wörter gehören nicht in den Titel.
        - recurrenceFrom: "done", wenn nur ein Abstand genannt ist ("jede Woche", "alle 30 Tage", "monatlich", "alle paar
          Wochen"): dann zählt er ab dem Abhaken. "due" bei einem festen Tag (Wochentag, Tag im Monat, Datum), bei "ab …" oder
          "fest". "nach Erledigung" heißt "done". Ohne Wiederholung "due".
        - recurrenceStart: der Tag, ab dem die Wiederholung gilt, als yyyy-MM-dd, nur wenn die Eingabe ihn nennt ("ab 4.1.");
          sonst leer.
        - reminderTime: die Uhrzeit, zu der an die Aufgabe erinnert werden soll, als HH:mm, nur wenn die Eingabe eine nennt
          ("um 15 Uhr", "15:30", "halb 3" = 14:30 oder 02:30 nach Sinn, "abends um 8" = 20:00, "um 8" ohne Hinweis = 08:00); sonst leer.
          Ihre Wörter gehören nicht in den Titel. Eine Uhrzeit ohne Tag in der Eingabe gibt keinen dueDate.
        - reminderPlace: nur wenn die Eingabe sagt, beim Ankommen an einem Ort oder beim Verlassen eines Orts zu erinnern
          ("wenn ich zuhause bin", "wenn ich im Büro ankomme", "beim Verlassen der Arbeit"): der Name dieses Orts genau so,
          wie er unter "Orte" steht (daheim, zu Hause = Zuhause); sonst leer. Ein Ort, der dort nicht steht, ist leer, und seine
          Wörter bleiben im Titel. Sonst gehören die Wörter nicht in den Titel.
        - reminderOn: "arrive" beim Ankommen, "leave" beim Verlassen; ohne reminderPlace "arrive".
        """;

    internal static readonly JsonObject Schema = new()
    {
        ["type"] = "object",
        ["properties"] = new JsonObject
        {
            ["title"] = new JsonObject { ["type"] = "string" },
            ["dueDate"] = new JsonObject { ["type"] = "string" },
            ["priority"] = new JsonObject { ["type"] = "string", ["enum"] = new JsonArray("1", "2", "3", "none") },
            ["recurrenceRule"] = new JsonObject { ["type"] = "string" },
            ["recurrenceFrom"] = new JsonObject { ["type"] = "string", ["enum"] = new JsonArray("due", "done") },
            ["recurrenceStart"] = new JsonObject { ["type"] = "string" },
            ["reminderTime"] = new JsonObject { ["type"] = "string" },
            ["reminderPlace"] = new JsonObject { ["type"] = "string" },
            ["reminderOn"] = new JsonObject { ["type"] = "string", ["enum"] = new JsonArray(PlaceReminder.Arrive, PlaceReminder.Leave) },
        },
        ["required"] = new JsonArray("title", "dueDate", "priority", "recurrenceRule", "recurrenceFrom", "recurrenceStart", "reminderTime", "reminderPlace", "reminderOn"),
        ["additionalProperties"] = false,
    };

    /// <summary>What the AI made of the input; <see cref="Recurrence"/> as JSON (null = none), unless <see cref="KeepsRecurrence"/>.</summary>
    private sealed record Reading(string Title, int? Priority, DateOnly? DueDate, string? Recurrence = null, bool KeepsRecurrence = true,
        IReadOnlyList<TaskReminder>? Reminders = null);

    /// <summary>One pass over all pending inputs. Returns how many tasks were finished.</summary>
    public async Task<int> RunAsync(CancellationToken ct = default)
    {
        await _running.WaitAsync(ct);
        try
        {
            var pending = await LoadAsync(ct);
            // Tasks that stopped waiting another way (edited, deleted) are forgotten.
            foreach (var id in _asked.Keys.Except(pending.Select(t => t.Id))) _asked.TryRemove(id, out _);
            if (pending.Count == 0) return 0;
            // 1. Ask (slow, outside the write lock).
            var readings = new Dictionary<Guid, Reading?>();
            foreach (var task in pending)
            {
                if (!ai.Enabled) readings[task.Id] = null; // nothing will ever read it: just no longer pending
                // Asked often enough without an answer (each question is awaited): given up.
                else if (_asked.TryGetValue(task.Id, out var asked) && asked.Count >= MaxAttempts) readings[task.Id] = null;
                else if (!ai.IsAvailable(AiOptions.Quick)) break;
                else if (ShouldAsk(task.Id, SyncTime.Now(time)) && await AskAsync(task, ct) is { } reading) readings[task.Id] = reading;
            }
            if (readings.Count == 0) return 0;

            // 2. Write on the current state, under the write lock: only tasks still pending with the same input.
            var response = await sync.PushCurrentAsync(async token =>
            {
                var current = (await LoadAsync(token)).ToDictionary(t => t.Id);
                var entries = new List<PushEnvelope>();
                foreach (var (id, reading) in readings)
                {
                    if (!current.TryGetValue(id, out var task) || task.Input != pending.First(p => p.Id == id).Input) continue;
                    var data = new JsonObject { ["inputPending"] = false };
                    if (reading is not null)
                    {
                        if (reading.Title.Length > 0 && reading.Title != task.Title) data["title"] = reading.Title;
                        if (reading.Priority != task.Priority) data["priority"] = reading.Priority;
                        if (reading.DueDate != task.DueDate)
                            data["dueDate"] = reading.DueDate?.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
                        if (!reading.KeepsRecurrence && !TaskRecurrence.SameJson(reading.Recurrence, task.RecurrenceJson))
                            data["recurrence"] = reading.Recurrence is { } r ? JsonNode.Parse(r) : null;
                        if (reading.Reminders is { } reminders && !task.Reminders.SequenceEqual(reminders))
                            data["reminders"] = TaskReminders.ToJson(reminders, task.RemindersJson);
                    }
                    // The task's own time: a real edit made after it (even offline) still wins.
                    entries.Add(new(TaskItem.TypeName, id, task.Version, task.ModifiedAt, false, data));
                }
                return entries;
            }, ct);
            foreach (var id in readings.Keys) _asked.TryRemove(id, out _);
            return response.Results.Count(r => r.Status == PushStatus.Accepted);
        }
        finally
        {
            _running.Release();
        }
    }

    private async Task<List<TaskItem>> LoadAsync(CancellationToken ct)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        return await db.Set<TaskItem>().AsNoTracking()
            .Where(t => t.DeletedAt == null && t.InputPending && t.Input != null)
            .OrderBy(t => t.CreatedAt).ThenBy(t => t.Id)
            .ToListAsync(ct);
    }

    private bool ShouldAsk(Guid id, DateTime now)
    {
        var asked = _asked.GetValueOrDefault(id);
        if (asked.Count > 0 && now - asked.Last < RetryAfter(asked.Count)) return false;
        _asked[id] = (now, asked.Count + 1);
        return true;
    }

    private async Task<Reading?> AskAsync(TaskItem task, CancellationToken ct)
    {
        var typed = calendar.DayOf(task.CreatedAt);
        var places = await PlaceNamesAsync(ct);
        var question = $"Eingabetag: {typed.ToString("dddd, yyyy-MM-dd", CultureInfo.GetCultureInfo("de-DE"))}\nOrte: {(places.Count == 0 ? "keine" : string.Join(", ", places.Select(p => p.Name)))}\nEingabe: {task.Input}";
        var answer = await ai.AskAsync(Instructions, question, Schema, ct);
        if (answer is null) return null;
        var title = Text(answer, "title")?.Trim() ?? "";
        if (title.Length > TaskItem.MaxTitleLength) title = title[..TaskItem.MaxTitleLength].Trim();
        var priority = Text(answer, "priority") is { } p && int.TryParse(p, CultureInfo.InvariantCulture, out var n) ? TaskPriorities.Known(n) : null;
        // A day before the one it was typed on is not what was meant: the one recognised offline stays then.
        DateOnly? due = DateOnly.TryParseExact(Text(answer, "dueDate"), "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var d) ? d : null;
        if (due < typed) due = task.DueDate;
        // No day in the input, but the task has one (seen under "Heute" when typed): it stays, else it would vanish.
        var offline = TaskInput.Parse(task.Input!, typed, now: calendar.TimeOf(task.CreatedAt));
        var offlineDay = offline.Spans.Any(s => s.Kind is TaskInput.Kind.Date or TaskInput.Kind.Recurrence);
        if (due is null && !offlineDay) due = task.DueDate;
        var (recurrence, keeps) = RecurrenceOf(answer, task, typed, ref due);
        var reminders = RemindersOf(answer, task, places);
        // The rules took a time ("Joh 3:16") that the AI says is none: the day it gave the task goes too. (A day picked
        // under "Heute" that happens to be the same cannot be told apart; it goes as well.)
        if (!offlineDay && offline.Spans.Any(s => s.Kind == TaskInput.Kind.Time) && !reminders.OfType<DueReminder>().Any() && due == offline.DueDate)
            due = null;
        log.LogInformation("AI read a task input: priority {Priority}, day {Day}", priority?.ToString(CultureInfo.InvariantCulture) ?? "-", due?.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture) ?? "-");
        // A time is a reminder on the task's day: one without a day gets the one recognised offline (or the day typed).
        // As offline: a time already past when it was typed is tomorrow.
        if (due is null && reminders.OfType<DueReminder>().FirstOrDefault() is { } at)
            due = task.DueDate ?? (at.Time <= calendar.TimeOf(task.CreatedAt) ? typed.AddDays(1) : typed);
        return new Reading(title.Length > 0 ? title : task.Title, priority, due, recurrence, keeps, reminders);
    }

    /// <summary>
    /// The recurrence the AI read (as stored JSON), anchored on its first day, which becomes the day. A rule this version does
    /// not understand, or no answer about it, keeps the one recognised offline; an empty rule removes it. COUNT becomes
    /// <c>remaining</c>; a rule with a day it is anchored to is fixed.
    /// </summary>
    private static (string? Json, bool Keeps) RecurrenceOf(JsonObject answer, TaskItem task, DateOnly typed, ref DateOnly? due)
    {
        // Keeping the offline one keeps its day too.
        (string?, bool) Keep(ref DateOnly? day)
        {
            if (task.RecurrenceJson is not null) day = task.DueDate;
            return (null, true);
        }
        if (Text(answer, "recurrenceRule")?.Trim() is not { } text) return Keep(ref due);
        if (text.Length == 0) return (null, false);
        int? remaining = null;
        var parts = text.Split(';', StringSplitOptions.TrimEntries | StringSplitOptions.RemoveEmptyEntries).ToList();
        if (parts.FirstOrDefault(p => p.StartsWith("COUNT=", StringComparison.OrdinalIgnoreCase)) is { } count)
        {
            if (!int.TryParse(count[6..], CultureInfo.InvariantCulture, out var n) || n is < 1 or > 9999) return Keep(ref due); // as the sync takes it
            remaining = n;
            parts.Remove(count);
        }
        if (RecurrenceRule.Parse(string.Join(';', parts)) is not { } rule) return Keep(ref due);
        DateOnly? start = DateOnly.TryParseExact(Text(answer, "recurrenceStart"), "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var s) && s >= typed ? s : null;
        var from = Text(answer, "recurrenceFrom") == TaskRecurrence.FromDone && rule.IsPlainInterval && start is null ? TaskRecurrence.FromDone : TaskRecurrence.FromDue;
        var offline = task.Recurrence;
        var ruleText = rule.ToString();
        // The same rule without the end day the offline one found ("bis …", "für 3 Wochen"): that end stays. Not a count:
        // "3 mal" may mean three times a day, which the AI may rightly leave out.
        if (offline?.Understood is { Until: not null } known && rule.Until is null
            && System.Text.RegularExpressions.Regex.Replace(known.ToString(), ";UNTIL=[0-9]{8}", "") == ruleText)
            ruleText = known.ToString();
        // The words it was recognised from are not known: those of the offline one if it found the same.
        var recurrence = new TaskRecurrence(ruleText, from, start ?? (due is { } d && d >= typed ? d : typed), remaining, offline?.Rule == ruleText ? offline.Input : null).Anchored();
        if (recurrence.First() is null) return Keep(ref due);
        due = recurrence.Start;
        return (recurrence.ToJson(task.RecurrenceJson is { } old ? JsonNode.Parse(old)!.AsObject() : null).ToJsonString(), false);
    }

    /// <summary>
    /// The reminders the AI read: a time on the task's day and a place by its name (a name that is not a place is none).
    /// They replace those recognised offline (still pending: nobody else set any); ones of other kinds stay.
    /// </summary>
    private static List<TaskReminder> RemindersOf(JsonObject answer, TaskItem task, IReadOnlyList<PlaceName> places)
    {
        var reminders = task.Reminders.Where(r => r is not DueReminder and not PlaceReminder).ToList();
        if (TaskReminders.TryTime(Text(answer, "reminderTime")?.Trim(), out var time)) reminders.Add(new DueReminder(time));
        if (Text(answer, "reminderPlace")?.Trim() is { Length: > 0 } name
            && places.FirstOrDefault(p => string.Equals(p.Name.Trim(), name, StringComparison.OrdinalIgnoreCase)) is { } place)
            reminders.Add(new PlaceReminder(place.Id, Text(answer, "reminderOn") == PlaceReminder.Leave ? PlaceReminder.Leave : PlaceReminder.Arrive));
        return reminders;
    }

    private async Task<IReadOnlyList<PlaceName>> PlaceNamesAsync(CancellationToken ct)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        return await db.Set<TaskPlace>().AsNoTracking().Where(p => p.DeletedAt == null).OrderBy(p => p.Position).Select(p => new PlaceName(p.Id, p.Name)).ToListAsync(ct);
    }

    private static string? Text(JsonObject answer, string name) =>
        answer[name]?.GetValueKind() == JsonValueKind.String ? answer[name]!.GetValue<string>() : null;
}

/// <summary>Runs the reader shortly after tasks change and every few minutes (picks up earlier failures).</summary>
internal sealed class TaskInputReaderService(
    TaskInputReader reader, EventBus events, TimeProvider time, ILogger<TaskInputReaderService> log) : BackgroundService
{
    private static readonly HashSet<string> Types = [TaskItem.TypeName];

    protected override async Task ExecuteAsync(CancellationToken ct)
    {
        var wake = Channel.CreateBounded<bool>(new BoundedChannelOptions(1) { FullMode = BoundedChannelFullMode.DropWrite });
        using var subscription = events.Subscribe(Types, _ => wake.Writer.TryWrite(true));
        await Task.Delay(TimeSpan.FromSeconds(30), time, ct); // not during short host runs (OpenAPI generation at build time)
        wake.Writer.TryWrite(true);
        while (!ct.IsCancellationRequested)
        {
            using (var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct))
            {
                timeout.CancelAfter(TimeSpan.FromMinutes(10));
                try { await wake.Reader.ReadAsync(timeout.Token); }
                catch (OperationCanceledException) when (!ct.IsCancellationRequested) { }
            }
            try
            {
                await Task.Delay(TimeSpan.FromSeconds(1), time, ct); // collect a burst of changes
                wake.Reader.TryRead(out _);
                await reader.RunAsync(ct); // its own push wakes it once more; that pass finds nothing to do
            }
            catch (Exception ex) when (!ct.IsCancellationRequested)
            {
                log.LogError(ex, "Reading task inputs failed");
            }
        }
    }
}
