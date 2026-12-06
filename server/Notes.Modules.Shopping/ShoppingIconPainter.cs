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

namespace Notes.Modules.Shopping;

/// <summary>
/// Draws an icon for every product on the list that has none, once: the icon stays until someone asks for a new one
/// (clears it). Drawing is slow and not cheap, so one at a time, at most <see cref="PerDay"/> a day, and a product whose
/// drawing failed waits <see cref="RetryAfter"/> (longer each time) and is given up after <see cref="MaxAttempts"/>.
/// </summary>
public sealed class ShoppingIconPainter(
    IDbContextFactory<NotesDbContext> dbFactory,
    SyncService sync,
    IStructuredAi ai,
    TimeProvider time,
    ILogger<ShoppingIconPainter> log,
    IConfiguration? config = null)
{
    public static readonly TimeSpan RetryAfter = TimeSpan.FromHours(1);

    /// <summary>A product the model cannot draw is not paid for over and over.</summary>
    public const int MaxAttempts = 4;

    /// <summary>Opus draws noticeably better icons than Haiku; it may think, and an SVG needs room.</summary>
    public static readonly AiOptions Options = new("claude-opus-5-5", AiEffort.Medium, TimeSpan.FromSeconds(120), 16000);

    /// <summary>Drawings (also failed ones) per UTC day, <c>Notes:Ai:IconsPerDay</c>: a bug must never burn money.</summary>
    public int PerDay { get; } = config?.GetValue<int?>("Notes:Ai:IconsPerDay") is { } n ? Math.Max(0, n) : 50;

    /// <summary>Failed drawings in a row per product, keyed to the product's version (see <see cref="Waiting"/>).</summary>
    private readonly ConcurrentDictionary<Guid, (int Count, DateTime At, long Version)> _failed = new();
    private readonly SemaphoreSlim _running = new(1, 1);
    private DateOnly _day;
    private int _drawnToday;

    internal const string Instructions = """
        Du zeichnest Icons für die Einträge einer Einkaufsliste, als SVG.

        Stil: wie ein modernes, farbiges Emoji (ähnlich Google Noto Emoji). Ein einzelnes, klar erkennbares Motiv, mittig,
        füllt die Fläche gut aus. Kräftige, flächige Farben mit sanften Verläufen oder einer helleren/dunkleren Fläche für
        Plastizität, abgerundete Formen. Kein Hintergrund, keine Schrift, keine Buchstaben, kein Rahmen.

        Zeig das Produkt so, wie man es im Laden kauft und sofort wiedererkennt (z. B. Kaffeepulver als Packung mit
        Kaffeebohnen darauf, nicht als Tasse). Es muss auch bei 24 px Größe noch erkennbar sein: wenige, große Formen.

        Technisch: genau ein <svg>-Element mit xmlns="http://www.w3.org/2000/svg" und viewBox="0 0 64 64", ohne width/height.
        Erlaubt: path, circle, ellipse, rect, polygon, polyline, line, g, defs, linearGradient, radialGradient, stop.
        Erlaubte Attribute: viewBox, d, cx, cy, r, rx, ry, x, y, width, height, x1, y1, x2, y2, fx, fy, points, fill, stroke,
        stroke-width, stroke-linecap, stroke-linejoin, stroke-dasharray, stroke-dashoffset, stroke-miterlimit, fill-rule,
        clip-rule, opacity, fill-opacity, stroke-opacity, transform, id, offset, stop-color, stop-opacity, gradientUnits,
        gradientTransform, spreadMethod.
        Farben als #rrggbb, rgb()/rgba(), Farbname oder none (nicht currentColor, nicht transparent); Verläufe nur als
        url(#id) auf einen eigenen Verlauf.
        Nicht erlaubt: text, image, script, style, filter, foreignObject, clipPath, mask, Animationen, externe Referenzen.
        Das SVG kommt in das Feld svg der Antwort, höchstens 3000 Zeichen.
        """;

    internal static readonly JsonObject Schema = new()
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
            foreach (var (id, name) in await MissingAsync(ct))
            {
                if (!ai.IsAvailable(Options)) break;
                // The queue may take minutes: the entry may be gone or the icon there by now.
                if (await StillMissingAsync(id, ct) is not { } version) continue;
                if (!TryStartDrawing()) break;
                // 1. Draw (slow, outside the write lock).
                var icon = await DrawAsync(name, ct);
                if (icon is null && !ai.IsAvailable(Options))
                {
                    // No answer at all (outage, rate limit, bad key; the AI pauses itself): not the product's fault and
                    // nothing paid, so it costs neither an attempt nor a drawing of the day. Tried again after the pause.
                    _drawnToday--;
                    break;
                }
                // 2. Store it right away (it is paid for), but only if the product still has none.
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

    /// <summary>Products of the entries on the list (in list order) that have no icon and are not waiting after a failure.</summary>
    private async Task<List<(Guid Id, string Name)>> MissingAsync(CancellationToken ct)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var items = await db.Set<ShoppingItem>().AsNoTracking().Where(i => i.DeletedAt == null).OrderBy(i => i.CreatedAt).ToListAsync(ct);
        if (items.Count == 0) return [];
        var products = await db.Set<ShoppingProduct>().AsNoTracking().Where(p => p.DeletedAt == null)
            .Select(p => new { p.Id, p.Name, p.Version, HasIcon = p.Icon != null }).ToDictionaryAsync(p => p.Id, ct);
        var now = SyncTime.Now(time);
        return items.GroupBy(i => ShoppingText.ProductId(i.Name))
            .Select(g => (g.Key, Product: products.GetValueOrDefault(g.Key), Name: g.First().Name))
            .Where(p => p.Product is not { HasIcon: true } && !Waiting(p.Key, p.Product?.Version ?? 0, now))
            .Select(p => (p.Key, p.Product?.Name ?? p.Name))
            .ToList();
    }

    /// <summary>
    /// After a failed drawing: <see cref="RetryAfter"/>, then twice as long each time, and after <see cref="MaxAttempts"/>
    /// no more. Any change to the product (renamed, icon cleared for a redraw) starts afresh.
    /// </summary>
    private bool Waiting(Guid id, long version, DateTime now) =>
        _failed.TryGetValue(id, out var f) && f.Version == version
        && (f.Count >= MaxAttempts || now - f.At < RetryAfter * Math.Pow(2, f.Count - 1));

    private void Failed(Guid id, long version)
    {
        var count = _failed.TryGetValue(id, out var f) && f.Version == version ? f.Count + 1 : 1;
        _failed[id] = (count, SyncTime.Now(time), version);
        if (count == MaxAttempts) log.LogWarning("Giving up on an icon for product {Id} after {Count} failed drawings", id, count);
    }

    /// <summary>The product's version (0 = none yet) while an entry still needs its icon, else null.</summary>
    private async Task<long?> StillMissingAsync(Guid id, CancellationToken ct)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var product = await db.Set<ShoppingProduct>().AsNoTracking().Where(p => p.Id == id && p.DeletedAt == null)
            .Select(p => new { p.Version, HasIcon = p.Icon != null }).FirstOrDefaultAsync(ct);
        if (product is { HasIcon: true }) return null;
        var names = await db.Set<ShoppingItem>().AsNoTracking().Where(i => i.DeletedAt == null).Select(i => i.Name).ToListAsync(ct);
        return names.Any(n => ShoppingText.ProductId(n) == id) ? product?.Version ?? 0 : null;
    }

    private bool TryStartDrawing()
    {
        var today = DateOnly.FromDateTime(time.GetUtcNow().UtcDateTime);
        if (today != _day) (_day, _drawnToday) = (today, 0);
        if (_drawnToday >= PerDay)
        {
            if (_drawnToday == PerDay) log.LogWarning("{Count} icons drawn today, no more until tomorrow (Notes:Ai:IconsPerDay)", PerDay);
            _drawnToday = PerDay + 1; // warn once
            return false;
        }
        _drawnToday++;
        return true;
    }

    private async Task<string?> DrawAsync(string name, CancellationToken ct)
    {
        var answer = await ai.AskAsync(Instructions, name, Schema, Options, ct);
        if (answer?["svg"] is not JsonValue v || v.GetValueKind() != JsonValueKind.String) return null;
        var icon = ShoppingIconSvg.Sanitize(v.GetValue<string>());
        if (icon is null) log.LogWarning("AI icon for {Name} was not a usable SVG", name);
        else log.LogInformation("AI drew an icon for {Name} ({Size} bytes)", name, System.Text.Encoding.UTF8.GetByteCount(icon));
        return icon;
    }

    private async Task<bool> StoreAsync(Guid id, string name, string icon, CancellationToken ct)
    {
        var response = await sync.PushCurrentAsync(async token =>
        {
            await using var db = await dbFactory.CreateDbContextAsync(token);
            var stored = await db.Set<ShoppingProduct>().AsNoTracking().FirstOrDefaultAsync(p => p.Id == id, token);
            if (stored is { DeletedAt: null, Icon: not null }) return [];
            var now = SyncTime.Now(time);
            if (stored is { DeletedAt: null })
                // The product's own time: a real edit made after it (even offline) still wins.
                return [new PushEnvelope(ShoppingProduct.TypeName, id, stored.Version, stored.ModifiedAt, false, new JsonObject { ["icon"] = icon })];
            // No product yet (or a deleted one): only if an entry still needs it, created as the classifier does.
            var names = await db.Set<ShoppingItem>().AsNoTracking().Where(i => i.DeletedAt == null).Select(i => i.Name).ToListAsync(token);
            if (!names.Any(n => ShoppingText.ProductId(n) == id)) return [];
            return [new PushEnvelope(ShoppingProduct.TypeName, id, stored?.Version, now, false, new JsonObject
            {
                ["createdAt"] = JsonFields.Value(now), ["name"] = name, ["category"] = null, ["emoji"] = null,
                ["purchaseCount"] = 0, ["lastPurchasedAt"] = null, ["lastStoreId"] = null, ["icon"] = icon,
            })];
        }, ct);
        return response.Results.Any(r => r.Status == PushStatus.Accepted);
    }
}

/// <summary>Runs the painter shortly after entries change and every few minutes (picks up earlier failures).</summary>
internal sealed class ShoppingIconPainterService(
    ShoppingIconPainter painter, IStructuredAi ai, EventBus events, TimeProvider time, ILogger<ShoppingIconPainterService> log) : BackgroundService
{
    private static readonly HashSet<string> Types = [ShoppingItem.TypeName, ShoppingProduct.TypeName];

    protected override async Task ExecuteAsync(CancellationToken ct)
    {
        if (!ai.Enabled) return; // emoji only
        var wake = Channel.CreateBounded<bool>(new BoundedChannelOptions(1) { FullMode = BoundedChannelFullMode.DropWrite });
        using var subscription = events.Subscribe(Types, _ => wake.Writer.TryWrite(true));
        await Task.Delay(TimeSpan.FromSeconds(45), time, ct); // not during short host runs; after the classifier's first pass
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
                await Task.Delay(TimeSpan.FromSeconds(2), time, ct); // collect a burst of changes
                wake.Reader.TryRead(out _);
                await painter.RunAsync(ct); // its own pushes wake it once more; that pass finds nothing to do
            }
            catch (Exception ex) when (!ct.IsCancellationRequested)
            {
                log.LogError(ex, "Drawing shopping icons failed");
            }
        }
    }
}
