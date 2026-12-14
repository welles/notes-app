using System.Collections.Concurrent;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Threading.Channels;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;
using Notes.Core.Ai;
using Notes.Core.Data;
using Notes.Core.Events;
using Notes.Core.Sync;

namespace Notes.Modules.Ideas;

/// <summary>
/// Does what the AI still has to do with freshly captured ideas (<see cref="Idea.Assist"/>), with the small model: a
/// title once the text is longer than a short line, dictation cleaned up (once), the context guessed. Each change is a
/// version of its own by <c>claude</c>, so what was captured stays in the history. A title waits until the text has rested
/// (<see cref="Settle"/>); cleaning up and the context only happen shortly after capture (<see cref="FreshFor"/>), never
/// to an idea worked on since. Own daily cap <c>Notes:Ai:IdeaCapturePerDay</c>.
/// </summary>
public sealed class IdeaCaptureReader(
    IDbContextFactory<NotesDbContext> dbFactory,
    SyncService sync,
    IStructuredAi ai,
    TimeProvider time,
    ILogger<IdeaCaptureReader> log,
    IConfiguration? config = null)
{
    /// <summary>A title is made only once the text has rested this long (it is not typed half-way).</summary>
    public static readonly TimeSpan Settle = TimeSpan.FromMinutes(1);

    /// <summary>Cleaning up and guessing the context only this long after capture (not after an outage of days).</summary>
    public static readonly TimeSpan FreshFor = TimeSpan.FromDays(1);

    /// <summary>A first line longer than this, or a second line, and an idea without a title gets one.</summary>
    public const int ShortLine = 60;

    /// <summary>Longer dictation is not cleaned up (the small model would have to write it all out again).</summary>
    public const int MaxTidyLength = 8_000;

    /// <summary>After this many questions without an answer an idea stops waiting (no endless paid retries).</summary>
    public const int MaxAttempts = 4;

    private static readonly TimeSpan[] Retries = [TimeSpan.FromMinutes(10), TimeSpan.FromHours(1), TimeSpan.FromHours(6)];

    /// <summary>Haiku with room for a whole cleaned-up dictation.</summary>
    public static readonly AiOptions Options = AiOptions.Quick with { Timeout = TimeSpan.FromSeconds(60), MaxTokens = 8192 };

    internal const string Instructions = """
        Du hilfst bei einer Ideensammlung. Du bekommst eine frisch erfasste Idee und erledigst genau die Aufgaben, die
        unter "Aufgaben" stehen.
        - title: ein knapper Titel für die Idee (2 bis 6 Wörter), in der Sprache des Texts, ohne Anführungszeichen und
          ohne Satzzeichen am Ende. Er benennt den Gegenstand, nicht die Art des Texts: "Kräuterbeet auf dem Balkon",
          nicht "Idee für den Balkon".
        - content: der Text als aufgeräumtes Diktat. Füllwörter (äh, ähm, also, halt, sozusagen, quasi …),
          Wiederholungen, Versprecher und abgebrochene Anläufe raus; Selbstkorrekturen umsetzen ("am Montag, nein,
          Dienstag" wird "am Dienstag"); gesprochene Satzzeichen ("Punkt", "Komma", "neue Zeile") umsetzen; Satzzeichen
          und Groß-/Kleinschreibung richten; ein Absatz, wo das Thema wechselt. Sonst bleibt der Wortlaut: nichts
          umformulieren, nichts zusammenfassen, nichts ergänzen, keine Formatierung hinzufügen.
        - context: der Bereich, in den die Idee am ehesten gehört, genau so geschrieben, wie er unter "Bereiche" steht.
        """;

    private readonly ConcurrentDictionary<Guid, (DateTime Last, int Count)> _asked = new();
    private readonly SemaphoreSlim _running = new(1, 1);
    private readonly Lock _countLock = new();
    private DateOnly _day;
    private int _askedToday;

    /// <summary>Questions a day at most (protects against a client that keeps asking for a job).</summary>
    public int PerDay { get; } = config?.GetValue<int?>("Notes:Ai:IdeaCapturePerDay") is { } n ? Math.Max(0, n) : 300;

    /// <summary>Longer than a short line: an idea like this, without a title, gets one.</summary>
    public static bool IsLong(string content)
    {
        var lines = content.Split('\n').Select(l => l.Trim()).Where(l => l.Length > 0).Take(2).ToList();
        return lines.Count > 1 || lines is [{ Length: > ShortLine }];
    }

    /// <summary>A title is on its way: the icon waits for it (it would be drawn twice).</summary>
    public static bool WaitsForAi(Idea idea) =>
        IdeaAssist.Has(idea.Assist, IdeaAssist.Tidy) || IdeaAssist.Has(idea.Assist, IdeaAssist.Context)
        || (IdeaAssist.Has(idea.Assist, IdeaAssist.Title) && idea.Title is null && IsLong(idea.Content));

    private sealed record Job(Idea Idea, IReadOnlyList<string> Ask, IReadOnlyList<string> Drop);

    private sealed record Answer(string? Title, string? Content, Guid? ContextId);

    /// <summary>One pass over all ideas with a job for the AI. Returns how many were changed.</summary>
    public async Task<int> RunAsync(CancellationToken ct = default)
    {
        await _running.WaitAsync(ct);
        try
        {
            var now = SyncTime.Now(time);
            var (ideas, contexts) = await LoadAsync(ct);
            foreach (var id in _asked.Keys.Except(ideas.Select(i => i.Id))) _asked.TryRemove(id, out _);
            var jobs = ideas.Select(i => JobOf(i, now, contexts.Count)).OfType<Job>().ToList();
            if (jobs.Count == 0) return 0;

            // 1. Ask (slow, outside the write lock).
            var answers = new Dictionary<Guid, (Job Job, Answer? Answer)>();
            foreach (var job in jobs)
            {
                if (job.Ask.Count == 0) answers[job.Idea.Id] = (job, null);
                else if (!ai.IsAvailable(Options)) continue; // asked again later (also when no key: dropped by JobOf)
                else if (_asked.TryGetValue(job.Idea.Id, out var asked) && asked.Count >= MaxAttempts) answers[job.Idea.Id] = (job with { Drop = [.. job.Drop, .. job.Ask], Ask = [] }, null);
                else if (!ShouldAsk(job.Idea.Id, now)) continue;
                else if (!CountToday()) { Uncount(job.Idea.Id); continue; }
                else if (await AskAsync(job, contexts, ct) is { } answer) answers[job.Idea.Id] = (job, answer);
            }
            if (answers.Count == 0) return 0;

            // 2. Write on the current state, under the write lock: only what still fits.
            var response = await sync.PushCurrentAsync(async token =>
            {
                await using var db = await dbFactory.CreateDbContextAsync(token);
                var ids = answers.Keys.ToList();
                var current = await db.Set<Idea>().AsNoTracking().Where(i => ids.Contains(i.Id) && i.DeletedAt == null).ToDictionaryAsync(i => i.Id, token);
                var entries = new List<PushEnvelope>();
                foreach (var (id, (job, answer)) in answers)
                {
                    if (!current.TryGetValue(id, out var idea)) continue;
                    var asked = job.Idea;
                    var data = new JsonObject();
                    var done = new List<string>(job.Drop);
                    if (answer is not null)
                    {
                        done.AddRange(job.Ask);
                        // Each only on the state it was made for; else it is dropped (edited meanwhile) or asked again.
                        var sameText = idea.Content == asked.Content;
                        if (answer.Content is { } content && sameText && content != idea.Content) data["content"] = content;
                        if (answer.Title is { } title && idea.Title is null && sameText) data["title"] = title;
                        if (answer.ContextId is { } contextId && idea.ContextId == asked.ContextId && contextId != idea.ContextId)
                            data["contextId"] = contextId.ToString();
                        if (!sameText && job.Ask.Contains(IdeaAssist.Title) && idea.Title is null) done.Remove(IdeaAssist.Title);
                    }
                    var ended = IdeaAssist.Of(idea.Assist).Intersect(done).ToList();
                    if (ended.Count > 0) data[IdeaAssist.DoneField] = new JsonArray([.. ended.Select(j => (JsonNode)JsonValue.Create(j))]);
                    if (data.Count == 0) continue;
                    // The idea's own time: a real edit made after it (even offline) still wins.
                    entries.Add(new PushEnvelope(Idea.TypeName, id, idea.Version, idea.ModifiedAt, false, data));
                }
                return entries;
            }, ct, new SyncAuthor(SyncAuthor.Claude, NewVersion: true));
            foreach (var (id, (job, answer)) in answers)
                if (answer is not null || job.Ask.Count == 0) _asked.TryRemove(id, out _);
            return response.Results.Count(r => r.Status == PushStatus.Accepted);
        }
        finally
        {
            _running.Release();
        }
    }

    /// <summary>What to ask about an idea now, and which jobs end without asking; null = nothing to do (yet).</summary>
    private Job? JobOf(Idea idea, DateTime now, int contexts)
    {
        var jobs = IdeaAssist.Of(idea.Assist);
        var ask = new List<string>();
        var drop = new List<string>();
        var fresh = now - idea.CreatedAt < FreshFor;
        var blank = string.IsNullOrWhiteSpace(idea.Content);
        if (jobs.Contains(IdeaAssist.Tidy))
        {
            if (!ai.Enabled || !fresh || blank || idea.Content.Length > MaxTidyLength || idea.IsArchived) drop.Add(IdeaAssist.Tidy);
            else ask.Add(IdeaAssist.Tidy);
        }
        if (jobs.Contains(IdeaAssist.Context))
        {
            if (!ai.Enabled || !fresh || blank || contexts < 2 || idea.IsArchived) drop.Add(IdeaAssist.Context);
            else ask.Add(IdeaAssist.Context);
        }
        if (jobs.Contains(IdeaAssist.Title))
        {
            if (!ai.Enabled || idea.Title is not null || idea.IsArchived) drop.Add(IdeaAssist.Title);
            // With the cleaning up (the text is as dictated, not being typed); else once it has rested and is long enough.
            else if (IsLong(idea.Content) && (ask.Count > 0 || idea.TouchedAt <= now - Settle)) ask.Add(IdeaAssist.Title);
        }
        return ask.Count == 0 && drop.Count == 0 ? null : new Job(idea, ask, drop);
    }

    private async Task<(List<Idea> Ideas, List<IdeaContext> Contexts)> LoadAsync(CancellationToken ct)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var ideas = await db.Set<Idea>().AsNoTracking()
            .Where(i => i.DeletedAt == null && i.Assist != null)
            .OrderBy(i => i.CreatedAt).ThenBy(i => i.Id)
            .ToListAsync(ct);
        var contexts = ideas.Count == 0 ? [] : await db.Set<IdeaContext>().AsNoTracking().Where(c => c.DeletedAt == null).OrderBy(c => c.Position).ToListAsync(ct);
        return (ideas, contexts);
    }

    private bool ShouldAsk(Guid id, DateTime now)
    {
        var asked = _asked.GetValueOrDefault(id);
        if (asked.Count > 0 && now - asked.Last < Retries[Math.Clamp(asked.Count - 1, 0, Retries.Length - 1)]) return false;
        _asked[id] = (now, asked.Count + 1);
        return true;
    }

    /// <summary>Not asked after all (today's cap): the attempt does not count.</summary>
    private void Uncount(Guid id)
    {
        if (_asked.TryGetValue(id, out var asked)) _asked[id] = asked.Count <= 1 ? (default, 0) : (asked.Last, asked.Count - 1);
    }

    private bool CountToday()
    {
        lock (_countLock)
        {
            var today = DateOnly.FromDateTime(time.GetUtcNow().UtcDateTime);
            if (today != _day) (_day, _askedToday) = (today, 0);
            if (_askedToday >= PerDay)
            {
                if (_askedToday == PerDay) log.LogWarning("{Count} ideas read by the AI today, no more until tomorrow (Notes:Ai:IdeaCapturePerDay)", PerDay);
                _askedToday = PerDay + 1; // warn once
                return false;
            }
            _askedToday++;
            return true;
        }
    }

    private async Task<Answer?> AskAsync(Job job, IReadOnlyList<IdeaContext> contexts, CancellationToken ct)
    {
        var properties = new JsonObject();
        foreach (var asked in job.Ask)
            properties[asked == IdeaAssist.Tidy ? "content" : asked] = asked == IdeaAssist.Context
                ? new JsonObject { ["type"] = "string", ["enum"] = new JsonArray([.. contexts.Select(c => (JsonNode)JsonValue.Create(c.Name))]) }
                : new JsonObject { ["type"] = "string" };
        var schema = new JsonObject
        {
            ["type"] = "object",
            ["properties"] = properties,
            ["required"] = new JsonArray([.. properties.Select(p => (JsonNode)JsonValue.Create(p.Key))]),
            ["additionalProperties"] = false,
        };
        var question = $"Aufgaben: {string.Join(", ", properties.Select(p => p.Key))}\n"
            + (job.Ask.Contains(IdeaAssist.Context) ? $"Bereiche: {string.Join(", ", contexts.Select(c => c.Name))}\n" : "")
            + $"Text:\n{job.Idea.Content}";
        var answer = await ai.AskAsync(Instructions, question, schema, Options, ct);
        if (answer is null) return null;

        string? title = null, content = null;
        Guid? contextId = null;
        if (job.Ask.Contains(IdeaAssist.Title) && Text(answer, "title")?.Trim().Trim('"', '„', '“', '»', '«').TrimEnd('.', '!', ' ') is { Length: > 0 and <= 80 } t)
            title = t;
        // Cleaned up, not rewritten: an answer much shorter or longer than the dictation is not used.
        if (job.Ask.Contains(IdeaAssist.Tidy) && Text(answer, "content")?.Trim() is { Length: > 0 } c
            && c.Length >= job.Idea.Content.Trim().Length / 2 && c.Length <= job.Idea.Content.Length * 6 / 5 + 20)
            content = c;
        if (job.Ask.Contains(IdeaAssist.Context) && Text(answer, "context")?.Trim() is { } name
            && contexts.FirstOrDefault(x => string.Equals(x.Name.Trim(), name, StringComparison.OrdinalIgnoreCase)) is { } context)
            contextId = context.Id;
        log.LogInformation("AI read a new idea: {Jobs}", string.Join(", ", job.Ask));
        return new Answer(title, content, contextId);
    }

    private static string? Text(JsonObject answer, string name) =>
        answer[name]?.GetValueKind() == JsonValueKind.String ? answer[name]!.GetValue<string>() : null;
}

/// <summary>Runs the reader shortly after ideas change and every minute (titles wait until the text has rested).</summary>
internal sealed class IdeaCaptureReaderService(
    IdeaCaptureReader reader, EventBus events, TimeProvider time, ILogger<IdeaCaptureReaderService> log) : BackgroundService
{
    private static readonly HashSet<string> Types = [Idea.TypeName];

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
                timeout.CancelAfter(IdeaCaptureReader.Settle);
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
                log.LogError(ex, "Reading new ideas failed");
            }
        }
    }
}
