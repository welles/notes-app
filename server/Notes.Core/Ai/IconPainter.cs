using System.Collections.Concurrent;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Threading.Channels;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;
using Notes.Core.Events;
using Notes.Core.Sync;

namespace Notes.Core.Ai;

/// <summary>
/// Draws an icon (<see cref="IconSvg"/>) for every subject of a module that needs one (a product on the shopping list, an
/// open task, …), once: the icon stays until someone asks for a new one (clears it) or the drawing style changes
/// (<see cref="IconSvg.Style"/>; then only once the subject is wanted again, after those without any icon). Drawing is
/// slow and not cheap, so one at a time, at most <see cref="PerDay"/> a day per painter, and a subject whose drawing failed
/// waits <see cref="RetryAfter"/> (longer each time) and is given up after <see cref="MaxAttempts"/>.
/// <para>
/// A module says what needs drawing (<see cref="CandidatesAsync"/>, <see cref="StillMissingAsync"/>), what the model is
/// told (<see cref="Prompt"/>) and how the icon is stored (<see cref="StoreAsync"/>).
/// </para>
/// </summary>
public abstract class IconPainter
{
    public static readonly TimeSpan RetryAfter = TimeSpan.FromHours(1);

    /// <summary>A subject the model cannot draw is not paid for over and over.</summary>
    public const int MaxAttempts = 4;

    /// <summary>Opus draws noticeably better icons than Haiku; it may think, and an SVG needs room.</summary>
    public static readonly AiOptions Options = new("claude-opus-5-5", AiEffort.Medium, TimeSpan.FromSeconds(120), 16000);

    /// <summary>Something that may need an icon: <c>Redraw</c> = it has one in an older style; <c>Version</c> of the stored entity (0 = none yet).</summary>
    protected readonly record struct Candidate(Guid Id, string Name, bool Redraw, long Version);

    private readonly IStructuredAi _ai;
    private readonly TimeProvider _time;
    private readonly ILogger _log;
    private readonly string _perDayKey;

    /// <summary>Failed drawings in a row per subject, keyed to its version (see <see cref="Waiting"/>).</summary>
    private readonly ConcurrentDictionary<Guid, (int Count, DateTime At, long Version)> _failed = new();
    private readonly SemaphoreSlim _running = new(1, 1);
    private DateOnly _day;
    private int _drawnToday;
    private int _redrawnToday;

    /// <param name="perDayKey">Configuration key of the daily cap (e.g. <c>Notes:Ai:IconsPerDay</c>), default 50.</param>
    protected IconPainter(IStructuredAi ai, TimeProvider time, ILogger log, IConfiguration? config, string perDayKey)
    {
        (_ai, _time, _log, _perDayKey) = (ai, time, log, perDayKey);
        PerDay = config?.GetValue<int?>(perDayKey) is { } n ? Math.Max(0, n) : 50;
    }

    /// <summary>The clock (for the times of the pushes that store icons).</summary>
    protected TimeProvider Time => _time;

    /// <summary>Drawings (also failed ones) per UTC day of this painter: a bug must never burn money.</summary>
    public int PerDay { get; }

    /// <summary>Entity types whose changes may mean something new to draw (wakes <see cref="IconPainterService{T}"/>).</summary>
    public abstract IReadOnlySet<string> WatchedTypes { get; }

    /// <summary>What the model is told (usually from <see cref="BuildPrompt"/>); the input is <see cref="Candidate.Name"/>.</summary>
    protected abstract string Prompt { get; }

    /// <summary>
    /// What needs an icon (none, or one in an older style), in the order it should be drawn; those without any icon are
    /// moved ahead of the redraws here.
    /// </summary>
    protected abstract Task<IReadOnlyList<Candidate>> CandidatesAsync(CancellationToken ct);

    /// <summary>
    /// When the next subject waiting for a moment of rest (see e.g. the ideas) may be drawn, or null if none waits: the
    /// service wakes up then instead of only at its next change or after ten minutes.
    /// </summary>
    public virtual Task<DateTime?> NextRestedAsync(CancellationToken ct) => Task.FromResult<DateTime?>(null);

    /// <summary>The subject's version (0 = none yet) while it still needs its icon (or one in today's style), else null.</summary>
    protected abstract Task<long?> StillMissingAsync(Guid id, CancellationToken ct);

    /// <summary>Stores a drawn icon (it is paid for) if the subject still has none in today's style; true if it was stored.</summary>
    protected abstract Task<bool> StoreAsync(Guid id, string name, string icon, CancellationToken ct);

    /// <summary>
    /// The prompt: <paramref name="intro"/> (what the icons are for and what the input is), the look every icon shares,
    /// <paramref name="motif"/> (one rule on what to show, as a list item), and the technical rules of <see cref="IconSvg"/>.
    /// </summary>
    protected static string BuildPrompt(string intro, string motif) => $"""
        {intro}

        Stil: ein schlichtes, symbolisches Piktogramm, wie ein flaches App-Icon, keine Illustration. Es wird sehr klein
        angezeigt (etwa 20 px) und muss dort auf einen Blick erkennbar sein.
        - Ein einziges Motiv als kräftige, einfache Silhouette, mittig, füllt die Fläche gut aus.
        - Höchstens drei flache Farben, die typisch für das Motiv sind. Keine Verläufe, keine Schatten, keine
          Glanzlichter, keine Umrisslinien um Flächen.
        - Höchstens etwa sechs Formen. Keine Kleinteile: keine Etiketten, Muster, Krümel, Tropfen, Blätter oder
          Spiegelungen, außer sie sind das, woran man das Motiv erkennt. Ein Strich als eigene Form ist mindestens 4 breit.
        {motif}
        - Kein Hintergrund, keine Schrift, keine Buchstaben, kein Rahmen.

        Technisch: genau ein <svg>-Element mit xmlns="http://www.w3.org/2000/svg" und viewBox="0 0 64 64", ohne width/height.
        Erlaubt: path, circle, ellipse, rect, polygon, polyline, line, g.
        Erlaubte Attribute: viewBox, d, cx, cy, r, rx, ry, x, y, width, height, x1, y1, x2, y2, points, fill, stroke,
        stroke-width, stroke-linecap, stroke-linejoin, stroke-dasharray, stroke-dashoffset, stroke-miterlimit, fill-rule,
        clip-rule, opacity, fill-opacity, stroke-opacity, transform.
        Farben als #rrggbb, rgb()/rgba(), Farbname oder none (nicht currentColor, nicht transparent, keine url()).
        Nicht erlaubt: Verläufe, text, image, script, style, filter, foreignObject, clipPath, mask, Animationen, externe Referenzen.
        Das SVG kommt in das Feld svg der Antwort, höchstens 1500 Zeichen.
        """;

    public static readonly JsonObject Schema = new()
    {
        ["type"] = "object",
        ["properties"] = new JsonObject { ["svg"] = new JsonObject { ["type"] = "string" } },
        ["required"] = new JsonArray("svg"),
        ["additionalProperties"] = false,
    };

    /// <summary>One pass: draws what is missing, one after the other. Returns how many icons were stored.</summary>
    public async Task<int> RunAsync(CancellationToken ct = default)
    {
        await _running.WaitAsync(ct);
        try
        {
            var stored = 0;
            var tried = new HashSet<Guid>();
            // Asked anew after each drawing (each may take minutes): a subject added meanwhile without any icon goes
            // ahead of the redraws still waiting.
            while ((await MissingAsync(ct)).Where(p => !tried.Contains(p.Id) && (!p.Redraw || MayRedraw())).Take(1).ToList() is [var next])
            {
                var (id, name) = (next.Id, next.Name);
                tried.Add(id);
                if (!_ai.IsAvailable(Options)) break;
                if (await StillMissingAsync(id, ct) is not { } version) continue;
                if (!TryStartDrawing()) break;
                if (next.Redraw) _redrawnToday++;
                // 1. Draw (slow, outside the write lock).
                var icon = await DrawAsync(name, ct);
                if (icon is null && !_ai.IsAvailable(Options))
                {
                    // No answer at all (outage, rate limit, bad key; the AI pauses itself): not the subject's fault and
                    // nothing paid, so it costs neither an attempt nor a drawing of the day. Tried again after the pause.
                    _drawnToday--;
                    if (next.Redraw) _redrawnToday--;
                    break;
                }
                // 2. Store it right away (it is paid for), but only if the subject still has no icon in today's style.
                if (icon is not null && await StoreAsync(id, name, icon, ct))
                {
                    _failed.TryRemove(id, out _);
                    stored++;
                }
                else if (icon is null || await StillMissingAsync(id, ct) is not null) Failed(id, version);
            }
            return stored;
        }
        finally
        {
            _running.Release();
        }
    }

    /// <summary>The candidates not waiting after a failure: first those without any icon, each in the module's order.</summary>
    private async Task<List<Candidate>> MissingAsync(CancellationToken ct)
    {
        var now = SyncTime.Now(_time);
        return (await CandidatesAsync(ct))
            .Where(c => !Waiting(c.Id, c.Version, now))
            .OrderBy(c => c.Redraw) // stable
            .ToList();
    }

    /// <summary>
    /// After a failed drawing: <see cref="RetryAfter"/>, then twice as long each time, and after <see cref="MaxAttempts"/>
    /// no more. Any change to the subject (renamed, icon cleared for a redraw) starts afresh.
    /// </summary>
    private bool Waiting(Guid id, long version, DateTime now) =>
        _failed.TryGetValue(id, out var f) && f.Version == version
        && (f.Count >= MaxAttempts || now - f.At < RetryAfter * Math.Pow(2, f.Count - 1));

    private void Failed(Guid id, long version)
    {
        var count = _failed.TryGetValue(id, out var f) && f.Version == version ? f.Count + 1 : 1;
        _failed[id] = (count, SyncTime.Now(_time), version);
        if (count == MaxAttempts) _log.LogWarning("Giving up on an icon for {Id} after {Count} failed drawings", id, count);
    }

    /// <summary>Redraws in a new style take at most half of the day's drawings: new subjects always have room.</summary>
    private bool MayRedraw()
    {
        NewDay();
        return _redrawnToday < (PerDay + 1) / 2;
    }

    private void NewDay()
    {
        var today = DateOnly.FromDateTime(_time.GetUtcNow().UtcDateTime);
        if (today != _day) (_day, _drawnToday, _redrawnToday) = (today, 0, 0);
    }

    private bool TryStartDrawing()
    {
        NewDay();
        if (_drawnToday >= PerDay)
        {
            if (_drawnToday == PerDay) _log.LogWarning("{Count} icons drawn today, no more until tomorrow ({Key})", PerDay, _perDayKey);
            _drawnToday = PerDay + 1; // warn once
            return false;
        }
        _drawnToday++;
        return true;
    }

    private async Task<string?> DrawAsync(string name, CancellationToken ct)
    {
        var answer = await _ai.AskAsync(Prompt, name, Schema, Options, ct);
        if (answer?["svg"] is not JsonValue v || v.GetValueKind() != JsonValueKind.String) return null;
        var icon = IconSvg.Sanitize(v.GetValue<string>()) is { } clean ? IconSvg.Mark(clean) : null;
        if (icon is not null && System.Text.Encoding.UTF8.GetByteCount(icon) > IconSvg.MaxBytes) icon = null;
        if (icon is null) _log.LogWarning("AI icon for {Name} was not a usable SVG", name);
        else _log.LogInformation("AI drew an icon for {Name} ({Size} bytes)", name, System.Text.Encoding.UTF8.GetByteCount(icon));
        return icon;
    }
}

/// <summary>Runs a painter shortly after its entities change and every few minutes (picks up earlier failures).</summary>
public sealed class IconPainterService<T>(T painter, IStructuredAi ai, EventBus events, TimeProvider time, ILogger<IconPainterService<T>> log)
    : BackgroundService where T : IconPainter
{
    /// <summary>Longest sleep without a change (a failed drawing's retry, a new day's cap).</summary>
    private static readonly TimeSpan Idle = TimeSpan.FromMinutes(10);

    protected override async Task ExecuteAsync(CancellationToken ct)
    {
        if (!ai.Enabled) return; // no icons
        var wake = Channel.CreateBounded<bool>(new BoundedChannelOptions(1) { FullMode = BoundedChannelFullMode.DropWrite });
        using var subscription = events.Subscribe(painter.WatchedTypes, _ => wake.Writer.TryWrite(true));
        await Task.Delay(TimeSpan.FromSeconds(45), time, ct); // not during short host runs; after the classifier's first pass
        wake.Writer.TryWrite(true);
        var sleep = Idle;
        while (!ct.IsCancellationRequested)
        {
            using (var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct))
            {
                timeout.CancelAfter(sleep);
                try { await wake.Reader.ReadAsync(timeout.Token); }
                catch (OperationCanceledException) when (!ct.IsCancellationRequested) { }
            }
            try
            {
                await Task.Delay(TimeSpan.FromSeconds(2), time, ct); // collect a burst of changes
                wake.Reader.TryRead(out _);
                await painter.RunAsync(ct); // its own pushes wake it once more; that pass finds nothing to do
                sleep = Idle;
                // Something still resting: wake up as soon as it may be drawn (a second later, the clock must have passed it).
                if (await painter.NextRestedAsync(ct) is { } rested)
                    sleep = TimeSpan.FromTicks(Math.Clamp((rested - SyncTime.Now(time)).Ticks, 0, Idle.Ticks)) + TimeSpan.FromSeconds(1);
            }
            catch (Exception ex) when (!ct.IsCancellationRequested)
            {
                sleep = Idle;
                log.LogError(ex, "Drawing icons failed ({Painter})", typeof(T).Name);
            }
        }
    }
}

public static class IconPainterServiceCollectionExtensions
{
    /// <summary>Registers a painter and the background service that runs it.</summary>
    public static IServiceCollection AddIconPainter<T>(this IServiceCollection services) where T : IconPainter
    {
        services.AddSingleton<T>();
        services.AddHostedService<IconPainterService<T>>();
        return services;
    }
}
