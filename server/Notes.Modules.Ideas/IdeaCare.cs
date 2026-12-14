using System.Collections.Concurrent;
using System.Text.Json;
using System.Text.Json.Nodes;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;
using Notes.Core.Ai;
using Notes.Core.Data;
using Notes.Core.Sync;
using Notes.Core.Web;

namespace Notes.Modules.Ideas;

/// <summary>
/// Looks after the living ideas of each context with the small model (<see cref="IdeaSuggestions"/>): which belong
/// together, which are the same, which are overtaken. Once the ideas have rested after a change (<see cref="Settle"/>),
/// at most every <see cref="Every"/>. Picks the context's "Idee von früher" once a day (without AI: at random). Hints are
/// written to the ideas as the care job (not a version, not a touch); dismissed ones stay so they do not come back.
/// Own daily cap <c>Notes:Ai:IdeaCarePerDay</c>.
/// </summary>
public sealed class IdeaCare(
    IDbContextFactory<NotesDbContext> dbFactory,
    SyncService sync,
    IStructuredAi ai,
    TimeProvider time,
    ILogger<IdeaCare> log,
    IConfiguration? config = null)
{
    /// <summary>A context is looked at again only after a change and this long after the last time.</summary>
    public static readonly TimeSpan Every = TimeSpan.FromHours(6);

    /// <summary>The ideas have rested this long since the last change (not while someone is typing).</summary>
    public static readonly TimeSpan Settle = TimeSpan.FromMinutes(10);

    /// <summary>"Loslassen?" only for ideas not touched for this long.</summary>
    public static readonly TimeSpan ReleaseAfter = TimeSpan.FromDays(90);

    /// <summary>"Idee von früher": ideas not touched for this long.</summary>
    public static readonly TimeSpan RevisitAfter = TimeSpan.FromDays(30);

    /// <summary>The ideas looked at, last touched first (the titles of more would not help the small model).</summary>
    public const int MaxIdeas = 150;

    /// <summary>Hints of one kind from one answer at most.</summary>
    public const int MaxHints = 10;

    /// <summary>Dismissed hints kept per idea (the oldest go).</summary>
    public const int MaxDismissed = 30;

    public static readonly AiOptions Options = AiOptions.Quick with { Timeout = TimeSpan.FromSeconds(90), MaxTokens = 4096 };

    internal const string Instructions = """
        Du pflegst eine Ideensammlung. Du bekommst die lebenden Ideen eines Bereichs, jede mit Nummer, Titel, Anfang des
        Texts und wie viele Tage sie nicht angefasst wurde, dazu die Paare, die schon miteinander verknüpft sind. Finde nur,
        was der Person wirklich hilft; lieber nichts als etwas Beliebiges.
        - related: zwei Ideen, die zusammengehören (eine baut auf der anderen auf, dasselbe Vorhaben von zwei Seiten), aber
          noch nicht verknüpft sind. Ein gemeinsames Wort oder Thema allein reicht nicht.
        - merge: zwei Ideen, die dieselbe Idee sind, etwa doppelt erfasst.
        - release: eine Idee, die lange nicht angefasst wurde und von einer neueren überholt ist (by): die neuere macht
          sie überflüssig.
        - reason: ein kurzer Satz (höchstens 15 Wörter), warum, in der Sprache der Ideen.
        """;

    internal const string RevisitInstructions = """
        Du suchst in einer Ideensammlung eine ältere Idee heraus, die heute wieder interessant sein könnte. Du bekommst die
        zuletzt bearbeiteten Ideen und ältere Ideen mit Nummer. Wähl die ältere, die am besten zu dem passt, woran zuletzt
        gearbeitet wurde, und sag in einem kurzen Satz (höchstens 12 Wörter) warum, in der Sprache der Ideen.
        """;

    private readonly ConcurrentDictionary<Guid, (DateTime At, DateTime Touched, int Set)> _cared = new();
    private readonly SemaphoreSlim _running = new(1, 1);
    private readonly Lock _countLock = new();
    private DateOnly _day;
    private int _askedToday;

    /// <summary>Questions a day at most.</summary>
    public int PerDay { get; } = config?.GetValue<int?>("Notes:Ai:IdeaCarePerDay") is { } n ? Math.Max(0, n) : 30;

    private sealed record Living(Idea Idea, string Title);

    /// <summary>One pass over all contexts. Returns how many ideas got new hints (or lost old ones).</summary>
    public async Task<int> RunAsync(CancellationToken ct = default)
    {
        await _running.WaitAsync(ct);
        try
        {
            var now = SyncTime.Now(time);
            var written = 0;
            foreach (var (context, ideas) in await LoadAsync(ct))
            {
                written += await RevisitAsync(ideas, now, ct);
                written += await CareAsync(context, ideas, now, ct);
            }
            return written;
        }
        finally
        {
            _running.Release();
        }
    }

    private async Task<List<(Guid Context, List<Living> Ideas)>> LoadAsync(CancellationToken ct)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var contexts = await db.Set<IdeaContext>().AsNoTracking().Where(c => c.DeletedAt == null).Select(c => c.Id).ToListAsync(ct);
        var ideas = await db.Set<Idea>().AsNoTracking().Where(i => i.DeletedAt == null).ToListAsync(ct);
        foreach (var gone in _cared.Keys.Except(contexts)) _cared.TryRemove(gone, out _);
        return [.. contexts.Select(c => (c, ideas.Where(i => i.ContextId == c && !i.IsArchived)
            .OrderByDescending(i => i.TouchedAt).ThenBy(i => i.Id)
            .Select(i => new Living(i, i.Title ?? ItemLink.TitleFrom(i.Content))).ToList()))];
    }

    // ---- related, merge, release ----

    private async Task<int> CareAsync(Guid context, List<Living> ideas, DateTime now, CancellationToken ct)
    {
        var touched = ideas.Count == 0 ? default : ideas.Max(i => i.Idea.TouchedAt);
        // Which ideas: one moved in, restored or archived changes it without a newer touch.
        var set = ideas.Aggregate(ideas.Count, (h, i) => h ^ i.Idea.Id.GetHashCode());
        if (_cared.TryGetValue(context, out var last) && ((touched <= last.Touched && set == last.Set) || now - last.At < Every)) return 0;
        if (now - touched < Settle || !ai.IsAvailable(Options)) return 0;
        var looked = ideas.Take(MaxIdeas).ToList();
        Dictionary<Guid, List<JsonObject>> hints = [];
        if (looked.Count >= 2)
        {
            if (!CountToday()) return 0;
            if (await AskAsync(looked, now, ct) is not { } found)
            {
                _cared[context] = (now, last.Touched, last.Set); // asked again after Every, or after the next change
                return 0;
            }
            hints = found;
        }
        _cared[context] = (now, touched, set);
        // A pair dismissed on either side (the app dismisses only its own) stays dismissed on both.
        var dismissedPairs = ideas.SelectMany(i => IdeaSuggestions.Of(i.Idea.Suggestions)
                .Where(h => IdeaSuggestions.IsMirrored(IdeaSuggestions.TypeOf(h)) && IdeaSuggestions.IsDismissed(h) && IdeaSuggestions.IdeaOf(h) is not null)
                .Select(h => (IdeaSuggestions.TypeOf(h)!, IdeaSuggestions.IdeaOf(h)!.Value, i.Idea.Id)))
            .ToHashSet();
        // Every looked-at idea gets exactly the hints found now (besides dismissed ones and unknown kinds); one it has
        // already stays as stored (no new version for a reworded reason).
        return await WriteAsync(looked.Select(i => i.Idea.Id), stored =>
        {
            var (id, current) = stored;
            var kept = Kept(current, ideas);
            var dismissed = kept.Where(IdeaSuggestions.IsDismissed).Select(IdeaSuggestions.Key).ToHashSet();
            var shown = current.Where(h => IdeaSuggestions.IsShown(IdeaSuggestions.TypeOf(h)) && !IdeaSuggestions.IsDismissed(h))
                .GroupBy(IdeaSuggestions.Key).ToDictionary(g => g.Key, g => g.First());
            var fresh = hints.GetValueOrDefault(id, [])
                .Where(h => !dismissed.Contains(IdeaSuggestions.Key(h))
                    && !(IdeaSuggestions.IdeaOf(h) is { } other && dismissedPairs.Contains((IdeaSuggestions.TypeOf(h)!, id, other))))
                .Select(h => shown.GetValueOrDefault(IdeaSuggestions.Key(h)) ?? h);
            return [.. kept, .. fresh];
        }, ct);
    }

    /// <summary>Of the stored hints: dismissed ones (about ideas that still live, the newest few), the day's pick, unknown kinds.</summary>
    private static List<JsonObject> Kept(List<JsonObject> current, List<Living> ideas)
    {
        var living = ideas.Select(i => i.Idea.Id).ToHashSet();
        var dismissed = current.Where(h => IdeaSuggestions.IsShown(IdeaSuggestions.TypeOf(h)) && IdeaSuggestions.IsDismissed(h)
            && IdeaSuggestions.IdeaOf(h) is { } other && living.Contains(other)).TakeLast(MaxDismissed);
        return [.. current.Where(h => !IdeaSuggestions.IsShown(IdeaSuggestions.TypeOf(h))), .. dismissed];
    }

    private async Task<Dictionary<Guid, List<JsonObject>>?> AskAsync(List<Living> ideas, DateTime now, CancellationToken ct)
    {
        var index = ideas.Select((i, n) => (i, n)).ToDictionary(x => x.i.Idea.Id, x => x.n + 1);
        var linked = new HashSet<(int, int)>();
        foreach (var idea in ideas)
            foreach (var link in ItemLink.In(idea.Idea.Content).Where(l => l.Kind == ItemLink.Idea))
                if (index.TryGetValue(link.Id, out var other) && other != index[idea.Idea.Id])
                    linked.Add(Pair(index[idea.Idea.Id], other));
        var question = "Ideen:\n" + string.Join("\n", ideas.Select(i =>
                $"{index[i.Idea.Id]}. {Line(i.Title)} ({(int)(now - i.Idea.TouchedAt).TotalDays} Tage) – {Line(Start(i.Idea.Content, i.Title))}"))
            + "\n\nSchon verknüpft: " + (linked.Count == 0 ? "keine" : string.Join(", ", linked.Select(p => $"{p.Item1}–{p.Item2}")));
        JsonObject Pairs(string a, string b) => new()
        {
            ["type"] = "array",
            ["items"] = new JsonObject
            {
                ["type"] = "object",
                ["properties"] = new JsonObject { [a] = new JsonObject { ["type"] = "integer" }, [b] = new JsonObject { ["type"] = "integer" }, ["reason"] = new JsonObject { ["type"] = "string" } },
                ["required"] = new JsonArray(a, b, "reason"),
                ["additionalProperties"] = false,
            },
        };
        var schema = new JsonObject
        {
            ["type"] = "object",
            ["properties"] = new JsonObject { ["related"] = Pairs("a", "b"), ["merge"] = Pairs("a", "b"), ["release"] = Pairs("idea", "by") },
            ["required"] = new JsonArray("related", "merge", "release"),
            ["additionalProperties"] = false,
        };
        var answer = await ai.AskAsync(Instructions, question, schema, Options, ct);
        if (answer is null) return null;

        Living? At(JsonObject item, string name) =>
            item[name] is JsonValue v && v.TryGetValue<int>(out var n) && n >= 1 && n <= ideas.Count ? ideas[n - 1] : null;
        IEnumerable<(Living A, Living B, string? Reason)> Read(string kind, string a, string b) =>
            (answer[kind] as JsonArray ?? []).OfType<JsonObject>()
                .Select(item => (A: At(item, a), B: At(item, b), Reason: Reason(item)))
                .Where(x => x.A is not null && x.B is not null && x.A != x.B)
                .Select(x => (x.A!, x.B!, x.Reason)).Take(MaxHints);

        var hints = new Dictionary<Guid, List<JsonObject>>();
        var seen = new HashSet<string>();
        void Add(Living on, string type, Living other, string? reason)
        {
            if (!seen.Add($"{on.Idea.Id}|{other.Idea.Id}")) return; // one hint per pair (merge before related)
            (hints.TryGetValue(on.Idea.Id, out var list) ? list : hints[on.Idea.Id] = []).Add(IdeaSuggestions.Hint(type, other.Idea.Id, reason));
        }
        foreach (var (a, b, reason) in Read("merge", "a", "b"))
        {
            Add(a, IdeaSuggestions.Merge, b, reason);
            Add(b, IdeaSuggestions.Merge, a, reason);
        }
        foreach (var (a, b, reason) in Read("related", "a", "b").Where(x => !linked.Contains(Pair(index[x.A.Idea.Id], index[x.B.Idea.Id]))))
        {
            Add(a, IdeaSuggestions.Related, b, reason);
            Add(b, IdeaSuggestions.Related, a, reason);
        }
        // Only what has rested long, overtaken by one touched since.
        foreach (var (old, by, reason) in Read("release", "idea", "by")
                     .Where(x => now - x.A.Idea.TouchedAt >= ReleaseAfter && x.B.Idea.TouchedAt > x.A.Idea.TouchedAt))
            Add(old, IdeaSuggestions.Release, by, reason);
        log.LogInformation("AI looked after {Count} ideas: {Hints} hints", ideas.Count, hints.Values.Sum(h => h.Count));
        return hints;
    }

    // ---- Idee von früher ----

    /// <summary>
    /// The context's "Idee von früher" for today, if it has none yet: the older idea that fits best to the last touched
    /// ones (without AI, or if it gives none: at random, the same all day).
    /// </summary>
    private async Task<int> RevisitAsync(List<Living> ideas, DateTime now, CancellationToken ct)
    {
        var day = DateOnly.FromDateTime(now).ToString("yyyy-MM-dd");
        var older = ideas.Where(i => now - i.Idea.TouchedAt >= RevisitAfter).ToList();
        var picked = ideas.Where(i => IdeaSuggestions.Of(i.Idea.Suggestions).Any(h => IdeaSuggestions.TypeOf(h) == IdeaSuggestions.Revisit)).ToList();
        if (picked.Any(i => DayOf(i.Idea) == day) && older.Count > 0 && picked.All(i => older.Contains(i))) return 0;
        if (older.Count == 0 && picked.Count == 0) return 0;

        Living? choice = null;
        string? reason = null;
        if (older.Count > 0)
        {
            var recent = ideas.Where(i => !older.Contains(i)).Take(10).ToList();
            var candidates = older.Take(MaxIdeas).ToList();
            if (recent.Count > 0 && ai.IsAvailable(Options) && CountToday())
                (choice, reason) = await AskRevisitAsync(recent, candidates, ct);
            choice ??= candidates[(int)((uint)HashCode.Combine(day, ideas[0].Idea.ContextId) % (uint)candidates.Count)];
        }
        var ids = picked.Select(i => i.Idea.Id).Concat(choice is null ? [] : [choice.Idea.Id]).Distinct();
        return await WriteAsync(ids, stored =>
        {
            var (id, current) = stored;
            var rest = current.Where(h => IdeaSuggestions.TypeOf(h) != IdeaSuggestions.Revisit).ToList();
            if (choice?.Idea.Id == id)
                rest.Add(new JsonObject { ["type"] = IdeaSuggestions.Revisit, ["reason"] = reason, ["day"] = day });
            return rest;
        }, ct);
    }

    private static string? DayOf(Idea idea) => IdeaSuggestions.Of(idea.Suggestions)
        .Where(h => IdeaSuggestions.TypeOf(h) == IdeaSuggestions.Revisit)
        .Select(h => h["day"] is JsonValue v && v.TryGetValue<string>(out var d) ? d : null).FirstOrDefault();

    private async Task<(Living?, string?)> AskRevisitAsync(List<Living> recent, List<Living> older, CancellationToken ct)
    {
        var question = "Zuletzt bearbeitet:\n" + string.Join("\n", recent.Select(i => $"- {Line(i.Title)}"))
            + "\n\nÄltere Ideen:\n" + string.Join("\n", older.Select((i, n) => $"{n + 1}. {Line(i.Title)} – {Line(Start(i.Idea.Content, i.Title))}"));
        var schema = new JsonObject
        {
            ["type"] = "object",
            ["properties"] = new JsonObject { ["idea"] = new JsonObject { ["type"] = "integer" }, ["reason"] = new JsonObject { ["type"] = "string" } },
            ["required"] = new JsonArray("idea", "reason"),
            ["additionalProperties"] = false,
        };
        var answer = await ai.AskAsync(RevisitInstructions, question, schema, Options, ct);
        return answer?["idea"] is JsonValue v && v.TryGetValue<int>(out var n) && n >= 1 && n <= older.Count ? (older[n - 1], Reason(answer)) : (null, null);
    }

    // ---- writing ----

    /// <summary>
    /// Writes the hints of the given ideas as <paramref name="hints"/> makes them from what is stored now (dismissals made
    /// meanwhile count). Not a touch and not a version.
    /// </summary>
    private async Task<int> WriteAsync(IEnumerable<Guid> ideas, Func<(Guid Id, List<JsonObject> Current), List<JsonObject>> hints, CancellationToken ct)
    {
        var ids = ideas.ToList();
        if (ids.Count == 0) return 0;
        var response = await sync.PushCurrentAsync(async token =>
        {
            await using var db = await dbFactory.CreateDbContextAsync(token);
            var current = await db.Set<Idea>().AsNoTracking().Where(i => ids.Contains(i.Id) && i.DeletedAt == null).ToListAsync(token);
            var entries = new List<PushEnvelope>();
            foreach (var idea in current)
            {
                var stored = IdeaSuggestions.Of(idea.Suggestions);
                var next = IdeaSuggestions.Store(hints((idea.Id, stored)));
                if (next == IdeaSuggestions.Store(stored)) continue;
                var data = new JsonObject
                {
                    ["suggestions"] = next is null ? null : JsonNode.Parse(next),
                    [IdeaSuggestions.SetField] = true,
                };
                // The idea's own time: a real edit made after it (even offline) still wins.
                entries.Add(new PushEnvelope(Idea.TypeName, idea.Id, idea.Version, idea.ModifiedAt, false, data));
            }
            return entries;
        }, ct, new SyncAuthor(SyncAuthor.Claude));
        return response.Results.Count(r => r.Status == PushStatus.Accepted);
    }

    private static (int, int) Pair(int a, int b) => a < b ? (a, b) : (b, a);

    private static string Line(string text) => text.ReplaceLineEndings(" ").Trim() is var t && t.Length > 120 ? t[..120] + "…" : t;

    /// <summary>The text after the title (or the first line), shortened.</summary>
    private static string Start(string content, string title)
    {
        var text = content.Trim();
        if (text.StartsWith(title, StringComparison.Ordinal)) text = text[title.Length..];
        return text.Length > 200 ? text[..200] : text;
    }

    private static string? Reason(JsonObject item) =>
        item["reason"]?.GetValueKind() == JsonValueKind.String && item["reason"]!.GetValue<string>().Trim() is { Length: > 0 } r
            ? (r.Length > 200 ? r[..200] : r) : null;

    private bool CountToday()
    {
        lock (_countLock)
        {
            var today = DateOnly.FromDateTime(time.GetUtcNow().UtcDateTime);
            if (today != _day) (_day, _askedToday) = (today, 0);
            if (_askedToday >= PerDay)
            {
                if (_askedToday == PerDay) log.LogWarning("The AI looked after ideas {Count} times today, no more until tomorrow (Notes:Ai:IdeaCarePerDay)", PerDay);
                _askedToday = PerDay + 1; // warn once
                return false;
            }
            _askedToday++;
            return true;
        }
    }
}

/// <summary>Runs the care job every few minutes (it decides itself which contexts are due).</summary>
internal sealed class IdeaCareService(IdeaCare care, TimeProvider time, ILogger<IdeaCareService> log) : BackgroundService
{
    public static readonly TimeSpan Interval = TimeSpan.FromMinutes(5);

    protected override async Task ExecuteAsync(CancellationToken ct)
    {
        await Task.Delay(TimeSpan.FromMinutes(1), time, ct); // not during short host runs (OpenAPI generation at build time)
        while (!ct.IsCancellationRequested)
        {
            try
            {
                await care.RunAsync(ct);
            }
            catch (Exception ex) when (!ct.IsCancellationRequested)
            {
                log.LogError(ex, "Looking after ideas failed");
            }
            await Task.Delay(Interval, time, ct);
        }
    }
}
