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
/// Fills in the category the user left empty: first from the product (what was used last time), otherwise the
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
        You sort grocery list entries from a German household. For the entry, give the supermarket section where it is
        usually found, as one of these keys:
           produce (fruit and vegetables), bakery (bread and baked goods), dairy (chilled: milk, cheese, yoghurt, butter, eggs, chilled ready meals),
           meat (meat, sausage, fish), frozen, pantry (pasta, rice, tins, jars, sauces), baking (flour, sugar, spices, oil),
           breakfast (cereal, spreads, coffee, tea), sweets (sweets, crisps, snacks), drinks, drugstore (personal care, medicine),
           household (cleaning, paper, bags), or none if no section fits.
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
        },
        ["required"] = new JsonArray("category"),
        ["additionalProperties"] = false,
    };

    /// <summary>One pass over all entries that lack a category. Returns how many entries got something.</summary>
    public async Task<int> RunAsync(CancellationToken ct = default)
    {
        await _running.WaitAsync(ct);
        try
        {
            // 1. Ask (slow, outside the write lock). The snapshot only decides whom to ask.
            var answers = new Dictionary<Guid, (string Name, string Category)>();
            // An answer only counts for what was asked: a category one of the entries already has is not overruled.
            var (open, products) = await LoadAsync(ct);
            if (open.Count == 0) return 0;
            foreach (var group in open.GroupBy(i => ShoppingText.ProductId(i.Name)))
            {
                if (!ai.IsAvailable(AiOptions.Quick)) break;
                var product = products.GetValueOrDefault(group.Key) is { DeletedAt: null } p ? p : null;
                var needsCategory = product?.Category is null && group.Any(i => i.Category is null);
                if (needsCategory && ShouldAsk(group.Key, SyncTime.Now(time)))
                {
                    var name = product?.Name ?? group.First().Name;
                    if (await AskAsync(name, ct) is { } category) answers[group.Key] = (name, category);
                }
            }

            // 2. Write from the current state, under the write lock: only fields that are still empty, nothing deleted.
            var response = await sync.PushCurrentAsync(async token =>
            {
                var (items, current) = await LoadAsync(token);
                var now = SyncTime.Now(time);
                var entries = new List<PushEnvelope>();
                var groups = items.GroupBy(i => ShoppingText.ProductId(i.Name)).ToDictionary(g => g.Key, g => g.ToList());
                // An answer is remembered on the product even when its entries are gone meanwhile.
                foreach (var key in groups.Keys.Union(answers.Keys))
                {
                    var group = groups.GetValueOrDefault(key) ?? [];
                    var stored = current.GetValueOrDefault(key);
                    var product = stored is { DeletedAt: null } ? stored : null;
                    var category = product?.Category ?? group.Select(i => i.Category).FirstOrDefault(c => c is not null);
                    if (category is null && answers.TryGetValue(key, out var answer))
                    {
                        var remember = new JsonObject { ["category"] = category = answer.Category };
                        if (product is null)
                        {
                            remember["createdAt"] = JsonFields.Value(now);
                            remember["name"] = answer.Name;
                            remember["purchaseCount"] = 0;
                        }
                        entries.Add(new(ShoppingProduct.TypeName, key, stored?.Version, product?.ModifiedAt ?? now, false, remember));
                    }

                    foreach (var item in group)
                    {
                        // The item's own time: any real edit made after it (even offline) still wins.
                        if (item.Category is null && category is not null)
                            entries.Add(new(ShoppingItem.TypeName, item.Id, item.Version, item.ModifiedAt, false, new JsonObject { ["category"] = category }));
                    }
                }
                return entries;
            }, ct);
            return response.Results.Count(r => r.EntityType == ShoppingItem.TypeName && r.Status == PushStatus.Accepted);
        }
        finally
        {
            _running.Release();
        }
    }

    private async Task<(List<ShoppingItem> Open, Dictionary<Guid, ShoppingProduct> Products)> LoadAsync(CancellationToken ct)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var open = await db.Set<ShoppingItem>().AsNoTracking()
            .Where(i => i.DeletedAt == null && i.Category == null).ToListAsync(ct);
        // Tombstones too: a deleted product is recreated on top of its version, but none of its values count.
        var products = await db.Set<ShoppingProduct>().AsNoTracking().ToDictionaryAsync(p => p.Id, ct);
        return (open, products);
    }

    private bool ShouldAsk(Guid product, DateTime now)
    {
        if (_asked.TryGetValue(product, out var last) && now - last < RetryAfter) return false;
        _asked[product] = now;
        return true;
    }

    private async Task<string?> AskAsync(string name, CancellationToken ct)
    {
        var answer = await ai.AskAsync(Instructions, name, Schema, ct);
        if (answer is null) return null;
        var key = answer["category"]?.GetValueKind() == System.Text.Json.JsonValueKind.String ? answer["category"]!.GetValue<string>() : null;
        // "none" is remembered as an answer, so the product is not asked again.
        var category = key == ShoppingCategories.None ? key : ShoppingCategories.Known(key);
        log.LogInformation("AI sorted {Name} into {Category}", name, category ?? "-");
        return category;
    }
}
/// <summary>Runs the classifier shortly after entries change and every few minutes (picks up earlier failures).</summary>
internal sealed class ShoppingClassifierService(
    ShoppingClassifier classifier, IStructuredAi ai, EventBus events, TimeProvider time, ILogger<ShoppingClassifierService> log) : BackgroundService
{
    private static readonly HashSet<string> Types = [ShoppingItem.TypeName, ShoppingProduct.TypeName];

    protected override async Task ExecuteAsync(CancellationToken ct)
    {
        var wake = Channel.CreateBounded<bool>(new BoundedChannelOptions(1) { FullMode = BoundedChannelFullMode.DropWrite });
        using var subscription = events.Subscribe(Types, _ => wake.Writer.TryWrite(true));
        if (!ai.Enabled) log.LogInformation("No AI key: shopping categories only come from known products");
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
                await classifier.RunAsync(ct); // its own push wakes it once more; that pass finds nothing to do
            }
            catch (Exception ex) when (!ct.IsCancellationRequested)
            {
                log.LogError(ex, "Sorting shopping entries failed");
            }
        }
    }
}
