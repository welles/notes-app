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
        """;

    internal static readonly JsonObject Schema = new()
    {
        ["type"] = "object",
        ["properties"] = new JsonObject
        {
            ["title"] = new JsonObject { ["type"] = "string" },
            ["dueDate"] = new JsonObject { ["type"] = "string" },
            ["priority"] = new JsonObject { ["type"] = "string", ["enum"] = new JsonArray("1", "2", "3", "none") },
        },
        ["required"] = new JsonArray("title", "dueDate", "priority"),
        ["additionalProperties"] = false,
    };

    private sealed record Reading(string Title, int? Priority, DateOnly? DueDate);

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
                else if (_asked.TryGetValue(task.Id, out var asked) && asked.Count >= MaxAttempts)
                {
                    // Given up, once the last answer had its time to come.
                    if (SyncTime.Now(time) - asked.Last >= RetryAfter(asked.Count)) readings[task.Id] = null;
                }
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
        var question = $"Eingabetag: {typed.ToString("dddd, yyyy-MM-dd", CultureInfo.GetCultureInfo("de-DE"))}\nEingabe: {task.Input}";
        var answer = await ai.AskAsync(Instructions, question, Schema, ct);
        if (answer is null) return null;
        var title = Text(answer, "title")?.Trim() ?? "";
        if (title.Length > TaskItem.MaxTitleLength) title = title[..TaskItem.MaxTitleLength].Trim();
        var priority = Text(answer, "priority") is { } p && int.TryParse(p, CultureInfo.InvariantCulture, out var n) ? TaskPriorities.Known(n) : null;
        // A day before the one it was typed on is not what was meant: the one recognised offline stays then.
        DateOnly? due = DateOnly.TryParseExact(Text(answer, "dueDate"), "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var d) ? d : null;
        if (due < typed) due = task.DueDate;
        // No day in the input, but the task has one (seen under "Heute" when typed): it stays, else it would vanish.
        if (due is null && TaskInput.Parse(task.Input!, typed).DueDate is null) due = task.DueDate;
        log.LogInformation("AI read a task input: priority {Priority}, day {Day}", priority?.ToString(CultureInfo.InvariantCulture) ?? "-", due?.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture) ?? "-");
        return new Reading(title.Length > 0 ? title : task.Title, priority, due);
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
