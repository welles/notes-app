using System.Collections.Concurrent;
using System.Text.Json.Nodes;
using System.Threading.Channels;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;
using Notes.Core.Ai;
using Notes.Core.Data;
using Notes.Core.Events;
using Notes.Core.Sync;

namespace Notes.Modules.Shopping;

/// <summary>
/// Fills in category and emoji the user left empty: first from the product (what was used last time), otherwise the
/// AI is asked once per product and the answer is remembered on it. Never overwrites a value that is set.
/// </summary>
public sealed class ShoppingClassifier(
    IDbContextFactory<NotesDbContext> dbFactory,
    SyncService sync,
    IStructuredAi ai,
    TimeProvider time,
    ILogger<ShoppingClassifier> log)
{
    /// <summary>A product the AI could not (fully) answer for is asked again at most this often.</summary>
    public static readonly TimeSpan RetryAfter = TimeSpan.FromHours(1);

    private readonly ConcurrentDictionary<Guid, DateTime> _asked = new();
    private readonly SemaphoreSlim _running = new(1, 1);

    internal const string Instructions = """
        You sort grocery list entries from a German household. For the entry, give
        1. the supermarket section where it is usually found, as one of these keys:
           produce (fruit and vegetables), bakery (bread and baked goods), dairy (chilled: milk, cheese, yoghurt, butter, eggs, chilled ready meals),
           meat (meat, sausage, fish), frozen, pantry (pasta, rice, tins, jars, sauces), baking (flour, sugar, spices, oil),
           breakfast (cereal, spreads, coffee, tea), sweets (sweets, crisps, snacks), drinks, drugstore (personal care, medicine),
           household (cleaning, paper, bags), or none if no section fits;
        2. one emoji that shows the item itself as closely as possible (eggs: 🥚, milk: 🥛), otherwise its kind.
        The entry is in German and may contain a brand or a typo.
        """;

    internal static readonly JsonObject Schema = new()
    {
        ["type"] = "object",
        ["properties"] = new JsonObject
        {
            ["category"] = new JsonObject
            {
                ["type"] = "string",
                ["enum"] = new JsonArray([.. ShoppingCategories.All.Select(c => (JsonNode)c.Key), "none"]),
            },
            ["emoji"] = new JsonObject { ["type"] = "string" },
        },
        ["required"] = new JsonArray("category", "emoji"),
        ["additionalProperties"] = false,
    };

    /// <summary>One pass over all entries that lack a category or an emoji. Returns how many entries got something.</summary>
    public async Task<int> RunAsync(CancellationToken ct = default)
    {
        await _running.WaitAsync(ct);
        try
        {
            List<ShoppingItem> open;
            Dictionary<Guid, ShoppingProduct> products;
            await using (var db = await dbFactory.CreateDbContextAsync(ct))
            {
                open = await db.Set<ShoppingItem>().AsNoTracking()
                    .Where(i => i.DeletedAt == null && (i.Category == null || i.Emoji == null)).ToListAsync(ct);
                if (open.Count == 0) return 0;
                products = await db.Set<ShoppingProduct>().AsNoTracking().Where(p => p.DeletedAt == null).ToDictionaryAsync(p => p.Id, ct);
            }

            var changed = 0;
            foreach (var group in open.GroupBy(i => ShoppingText.ProductId(i.Name)))
            {
                products.TryGetValue(group.Key, out var product);
                var category = ShoppingCategories.Known(product?.Category);
                var emoji = product?.Emoji;
                var entries = new List<PushEnvelope>();
                var now = SyncTime.Now(time);

                var name = product?.Name ?? group.First().Name;
                if ((category is null || emoji is null) && ai.Enabled && ShouldAsk(group.Key, now))
                {
                    var (aiCategory, aiEmoji) = await AskAsync(name, ct);
                    var remember = new JsonObject();
                    if (product?.Category is null && aiCategory is not null) remember["category"] = category = aiCategory;
                    if (emoji is null && aiEmoji is not null) remember["emoji"] = emoji = aiEmoji;
                    if (product is null)
                    {
                        remember["createdAt"] = JsonFields.Value(now);
                        remember["name"] = name;
                        remember["purchaseCount"] = 0;
                    }
                    if (remember.Count > 0 && (product is not null || category is not null || emoji is not null))
                        entries.Add(new(ShoppingProduct.TypeName, group.Key, product?.Version, now, false, remember));
                }

                foreach (var item in group)
                {
                    var data = new JsonObject();
                    if (item.Category is null && category is not null) data["category"] = category;
                    if (item.Emoji is null && emoji is not null) data["emoji"] = emoji;
                    if (data.Count == 0) continue;
                    entries.Add(new(ShoppingItem.TypeName, item.Id, item.Version, now, false, data));
                    changed++;
                }
                if (entries.Count > 0) await sync.PushAsync(entries, PushOrigin.Local, ct: ct);
            }
            return changed;
        }
        finally
        {
            _running.Release();
        }
    }

    private bool ShouldAsk(Guid product, DateTime now)
    {
        if (_asked.TryGetValue(product, out var last) && now - last < RetryAfter) return false;
        _asked[product] = now;
        return true;
    }

    private async Task<(string? Category, string? Emoji)> AskAsync(string name, CancellationToken ct)
    {
        var answer = await ai.AskAsync(Instructions, name, Schema, ct);
        if (answer is null) return (null, null);
        var category = ShoppingCategories.Known(answer["category"]?.GetValueKind() == System.Text.Json.JsonValueKind.String ? answer["category"]!.GetValue<string>() : null);
        var emoji = answer["emoji"]?.GetValueKind() == System.Text.Json.JsonValueKind.String ? Emoji(answer["emoji"]!.GetValue<string>()) : null;
        log.LogInformation("AI sorted {Name} into {Category} {Emoji}", name, category ?? "-", emoji ?? "-");
        return (category, emoji);
    }

    /// <summary>A short run of symbols, no letters or digits (the model sometimes adds words).</summary>
    internal static string? Emoji(string value)
    {
        var v = value.Trim();
        return v.Length is > 0 and <= 16 && !v.Any(c => c < 128 && char.IsLetterOrDigit(c)) ? v : null;
    }
}

/// <summary>Runs the classifier shortly after entries change and every few minutes (picks up earlier failures).</summary>
internal sealed class ShoppingClassifierService(ShoppingClassifier classifier, IStructuredAi ai, EventBus events, ILogger<ShoppingClassifierService> log) : BackgroundService
{
    private static readonly HashSet<string> Types = [ShoppingItem.TypeName, ShoppingProduct.TypeName];

    protected override async Task ExecuteAsync(CancellationToken ct)
    {
        var wake = Channel.CreateBounded<bool>(new BoundedChannelOptions(1) { FullMode = BoundedChannelFullMode.DropWrite });
        using var subscription = events.Subscribe(Types, _ => wake.Writer.TryWrite(true));
        if (!ai.Enabled) log.LogInformation("No AI key: shopping categories and emoji only come from known products");
        await Task.Delay(TimeSpan.FromSeconds(30), ct); // not during short host runs (OpenAPI generation at build time)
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
                await Task.Delay(TimeSpan.FromSeconds(1), ct); // collect a burst of changes
                await classifier.RunAsync(ct);
            }
            catch (Exception ex) when (ex is not OperationCanceledException)
            {
                log.LogError(ex, "Sorting shopping entries failed");
            }
        }
    }
}
