using System.Text.Json.Nodes;
using Microsoft.EntityFrameworkCore;
using Notes.Core.Data;
using Notes.Core.Sync;

namespace Notes.Modules.Shopping;

/// <summary>What the item dialog shows and saves. The category is also remembered for the product.</summary>
public sealed record ShoppingItemEdit(string Name, string? Quantity, string? Category, Guid? StoreId);

/// <summary>
/// Shopping list operations for the web UI. Every write is a push through <see cref="SyncService"/> (same rules as the apps).
/// </summary>
public sealed class ShoppingService(IDbContextFactory<NotesDbContext> dbFactory, SyncService sync, TimeProvider time)
{
    /// <summary>
    /// A checked item stays on screen this long (struck through, can be unticked), then the device that checked it puts it away.
    /// </summary>
    public static readonly TimeSpan CheckedLinger = TimeSpan.FromSeconds(1);

    /// <summary>Checked items still there after this are put away by the server (the device was gone before it could).</summary>
    public static readonly TimeSpan LeftoverAfter = TimeSpan.FromMinutes(1);

    public async Task<IReadOnlyList<ShoppingItem>> ListItemsAsync(CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        return await db.Set<ShoppingItem>().AsNoTracking().Where(i => i.DeletedAt == null).OrderBy(i => i.CreatedAt).ToListAsync(ct);
    }

    public async Task<ShoppingItem?> GetItemAsync(Guid id, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        return await db.Set<ShoppingItem>().AsNoTracking().FirstOrDefaultAsync(i => i.Id == id, ct);
    }

    public async Task<IReadOnlyList<ShoppingStore>> ListStoresAsync(CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        return await db.Set<ShoppingStore>().AsNoTracking().Where(s => s.DeletedAt == null).OrderBy(s => s.Position).ThenBy(s => s.CreatedAt).ToListAsync(ct);
    }

    public async Task<ShoppingProduct?> GetProductAsync(string name, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var id = ShoppingText.ProductId(name);
        return await db.Set<ShoppingProduct>().AsNoTracking().FirstOrDefaultAsync(p => p.Id == id && p.DeletedAt == null, ct);
    }

    /// <summary>Icons of the products that have one, by product id.</summary>
    public async Task<IReadOnlyDictionary<Guid, string>> ListIconsAsync(CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        return await db.Set<ShoppingProduct>().AsNoTracking().Where(p => p.DeletedAt == null && p.Icon != null)
            .ToDictionaryAsync(p => p.Id, p => p.Icon!, ct);
    }

    /// <summary>"Icon neu zeichnen": the product forgets its icon, the painter draws a new one.</summary>
    public async Task ClearIconAsync(string name, CancellationToken ct = default)
    {
        if (await GetProductAsync(name, ct) is not { Icon: not null } product) return;
        await sync.PushAsync([new PushEnvelope(ShoppingProduct.TypeName, product.Id, product.Version, SyncTime.Now(time), false,
            new JsonObject { ["icon"] = null })], PushOrigin.Local, ct: ct);
    }

    /// <summary>
    /// Products for the input: without a query the most recently bought ones, otherwise matching names
    /// (prefix first, then frequent ones). Products already waiting on the list and ones never bought are left out.
    /// </summary>
    public async Task<IReadOnlyList<ShoppingProduct>> SuggestAsync(string? query, int limit = 12, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var waiting = (await db.Set<ShoppingItem>().AsNoTracking().Where(i => i.DeletedAt == null && i.CheckedAt == null).Select(i => i.Name).ToListAsync(ct))
            .Select(ShoppingText.ProductId).ToHashSet();
        // Only what was actually bought once: typos that never made it into the trolley do not come back.
        var products = (await db.Set<ShoppingProduct>().AsNoTracking().Where(p => p.DeletedAt == null && p.PurchaseCount > 0).ToListAsync(ct))
            .Where(p => !waiting.Contains(p.Id));

        var q = string.IsNullOrWhiteSpace(query) ? null : ShoppingText.Normalize(ShoppingText.Split(query).Name);
        if (q is null)
            return products.Where(p => p.LastPurchasedAt is not null)
                .OrderByDescending(p => p.LastPurchasedAt).ThenByDescending(p => p.PurchaseCount).Take(limit).ToList();

        return products
            .Select(p => (p, name: ShoppingText.Normalize(p.Name)))
            .Where(x => x.name.Contains(q, StringComparison.Ordinal))
            .OrderByDescending(x => x.name.StartsWith(q, StringComparison.Ordinal))
            .ThenByDescending(x => x.p.PurchaseCount).ThenByDescending(x => x.p.LastPurchasedAt).ThenBy(x => x.name, StringComparer.Ordinal)
            .Take(limit).Select(x => x.p).ToList();
    }

    /// <summary>
    /// Adds "2 Milch" to the list (for <paramref name="storeId"/> or any shop) with what is known about the product.
    /// Returns the existing entry instead if the product is already waiting on the list.
    /// With <paramref name="split"/> false the input is taken as the name as it is (a suggestion such as "7 Up").
    /// A quantity typed for an entry that is already waiting replaces its quantity.
    /// </summary>
    public async Task<(Guid Id, bool Existed)> AddAsync(string input, Guid? storeId = null, bool split = true, CancellationToken ct = default)
    {
        var (quantity, name) = split ? ShoppingText.Split(input) : (null, ShoppingText.Clean(input));
        if (name.Length == 0) throw new ArgumentException("Name is empty.", nameof(input));
        var productId = ShoppingText.ProductId(name);

        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var waiting = (await db.Set<ShoppingItem>().AsNoTracking().Where(i => i.DeletedAt == null && i.CheckedAt == null).ToListAsync(ct))
            .FirstOrDefault(i => ShoppingText.ProductId(i.Name) == productId);
        if (waiting is not null)
        {
            if (quantity is not null && quantity != waiting.Quantity)
                await sync.PushAsync([new PushEnvelope(ShoppingItem.TypeName, waiting.Id, waiting.Version, SyncTime.Now(time), false,
                    new JsonObject { ["quantity"] = quantity })], PushOrigin.Local, ct: ct);
            return (waiting.Id, true);
        }

        var product = await db.Set<ShoppingProduct>().AsNoTracking().FirstOrDefaultAsync(p => p.Id == productId, ct);
        var now = SyncTime.Now(time);
        var id = Guid.CreateVersion7();
        var entries = new List<PushEnvelope>
        {
            new(ShoppingItem.TypeName, id, null, now, false, new JsonObject
            {
                ["createdAt"] = JsonFields.Value(now),
                ["name"] = product is { DeletedAt: null } ? product.Name : name,
                ["quantity"] = quantity,
                ["category"] = product?.DeletedAt is null ? product?.Category : null,
                ["storeId"] = storeId?.ToString(),
                ["checkedAt"] = null,
            }),
        };
        if (product is null || product.DeletedAt is not null)
            entries.Add(new(ShoppingProduct.TypeName, productId, product?.Version, now, false, new JsonObject
            {
                ["createdAt"] = JsonFields.Value(now), ["name"] = name, ["category"] = null,
                ["purchaseCount"] = 0, ["lastPurchasedAt"] = null, ["lastStoreId"] = null,
            }));
        await sync.PushAsync(entries, PushOrigin.Local, atomic: true, ct);
        return (id, false);
    }

    /// <summary>Saves the dialog. The category also goes to the product, so the next "Milch" gets them right away.</summary>
    public async Task<PushEntryResult> UpdateAsync(ShoppingItem current, ShoppingItemEdit edit, CancellationToken ct = default)
    {
        var name = ShoppingText.Clean(edit.Name);
        if (name.Length == 0) name = current.Name;
        var quantity = string.IsNullOrWhiteSpace(edit.Quantity) ? null : edit.Quantity.Trim();

        var data = new JsonObject();
        if (name != current.Name) data["name"] = name;
        if (quantity != current.Quantity) data["quantity"] = quantity;
        if (edit.Category != current.Category) data["category"] = edit.Category;
        if (edit.StoreId != current.StoreId) data["storeId"] = edit.StoreId?.ToString();

        var now = SyncTime.Now(time);
        var entries = new List<PushEnvelope> { new(ShoppingItem.TypeName, current.Id, current.Version, now, false, data) };
        await using (var db = await dbFactory.CreateDbContextAsync(ct))
        {
            var productId = ShoppingText.ProductId(name);
            var product = await db.Set<ShoppingProduct>().AsNoTracking().FirstOrDefaultAsync(p => p.Id == productId, ct);
            if (product is null || product.DeletedAt is not null)
                entries.Add(new(ShoppingProduct.TypeName, productId, product?.Version, now, false, new JsonObject
                {
                    ["createdAt"] = JsonFields.Value(now), ["name"] = name, ["category"] = edit.Category,
                    ["purchaseCount"] = 0, ["lastPurchasedAt"] = null, ["lastStoreId"] = null,
                }));
            else
            {
                // The product learns what the user changed in this edit. After a rename the two fill each other's gaps,
                // but an untouched value never overrides what the product learned since.
                var renamed = data.ContainsKey("name");
                var remember = new JsonObject();
                Merge("category", edit.Category, product.Category);
                if (remember.Count > 0) entries.Add(new(ShoppingProduct.TypeName, productId, product.Version, now, false, remember));

                void Merge(string field, string? value, string? known)
                {
                    if (data.ContainsKey(field))
                    {
                        // Cleared together with a rename: only this entry loses it, the product keeps what it knows.
                        if (value != known && !(renamed && value is null)) remember[field] = value;
                    }
                    else if (renamed && value is null && known is not null) data[field] = known;
                    else if (renamed && value is not null && known is null) remember[field] = value;
                }
            }
        }
        return (await sync.PushAsync(entries, PushOrigin.Local, ct: ct)).Results[0];
    }

    public async Task SetCheckedAsync(ShoppingItem item, bool isChecked, CancellationToken ct = default)
    {
        if (isChecked == (item.CheckedAt is not null)) return;
        var now = SyncTime.Now(time);
        await sync.PushAsync([new PushEnvelope(ShoppingItem.TypeName, item.Id, item.Version, now, false,
            new JsonObject { ["checkedAt"] = isChecked ? JsonFields.Value(now) : null })], PushOrigin.Local, ct: ct);
    }

    /// <summary>Deletes as tombstone (undo with <see cref="RestoreItemAsync"/>). Uses the current version, so a change made meanwhile on another device does not block it.</summary>
    public async Task<PushEntryResult?> DeleteItemAsync(Guid id, CancellationToken ct = default)
    {
        if (await GetItemAsync(id, ct) is not { DeletedAt: null } item) return null;
        return (await sync.PushAsync([new PushEnvelope(ShoppingItem.TypeName, id, item.Version, SyncTime.Now(time), true, null)], PushOrigin.Local, ct: ct)).Results[0];
    }

    public async Task RestoreItemAsync(Guid id, CancellationToken ct = default)
    {
        if (await GetItemAsync(id, ct) is not { } item) return;
        await sync.PushAsync([new PushEnvelope(ShoppingItem.TypeName, id, item.Version, SyncTime.Now(time), false, [])], PushOrigin.Local, ct: ct);
    }

    /// <summary>
    /// Ends the shopping trip: checked items leave the list and count as bought for their product
    /// (feeds "last bought" and the ranking of suggestions). With <paramref name="checkedBefore"/> only older ones, with
    /// <paramref name="ids"/> only those. Returns how many were put away.
    /// </summary>
    public async Task<int> CompleteAsync(DateTime? checkedBefore = null, IReadOnlyCollection<Guid>? ids = null, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var done = await db.Set<ShoppingItem>().AsNoTracking()
            .Where(i => i.DeletedAt == null && i.CheckedAt != null && (checkedBefore == null || i.CheckedAt < checkedBefore))
            .Where(i => ids == null || ids.Contains(i.Id))
            .ToListAsync(ct);
        if (done.Count == 0) return 0;

        var now = SyncTime.Now(time);
        var entries = done.Select(i => new PushEnvelope(ShoppingItem.TypeName, i.Id, i.Version, now, true, null)).ToList();
        var products = await db.Set<ShoppingProduct>().AsNoTracking().ToDictionaryAsync(p => p.Id, ct);
        foreach (var group in done.GroupBy(i => ShoppingText.ProductId(i.Name)))
        {
            var last = group.MaxBy(i => i.CheckedAt)!;
            products.TryGetValue(group.Key, out var product);
            var bought = product?.DeletedAt is null ? product?.PurchaseCount ?? 0 : 0;
            var data = new JsonObject
            {
                ["purchaseCount"] = bought + 1,
                ["lastPurchasedAt"] = JsonFields.Value(product?.LastPurchasedAt > last.CheckedAt ? product.LastPurchasedAt : last.CheckedAt),
                ["lastStoreId"] = last.StoreId?.ToString(),
            };
            if (product is null || product.DeletedAt is not null)
            {
                data["createdAt"] = JsonFields.Value(now);
                data["name"] = last.Name;
                data["category"] = last.Category;
            }
            entries.Add(new(ShoppingProduct.TypeName, group.Key, product?.Version, now, false, data));
        }
        await sync.PushAsync(entries, PushOrigin.Local, atomic: true, ct);
        return done.Count;
    }

    /// <summary>All products for the "Produkte" view, by name.</summary>
    public async Task<IReadOnlyList<ShoppingProduct>> ListProductsAsync(CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        return (await db.Set<ShoppingProduct>().AsNoTracking().Where(p => p.DeletedAt == null).ToListAsync(ct))
            .OrderBy(p => ShoppingText.Normalize(p.Name), StringComparer.Ordinal).ToList();
    }

    /// <summary>
    /// Saves a product from the "Produkte" view. A new name that is another product (the id comes from the name) moves
    /// everything there: an existing one gets the purchases added and keeps its own category and icon unless they are
    /// empty or the category was changed here; otherwise it is created with this product's values. The old product is
    /// deleted, and open entries with its name are renamed (or removed if the new name is already on the list).
    /// </summary>
    public async Task UpdateProductAsync(ShoppingProduct shown, string name, string? category, CancellationToken ct = default)
    {
        // Written on the stored version (the painter or "Icon neu zeichnen" may have changed it while the dialog was open);
        // what the user changed is judged against what the dialog showed.
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        if (await db.Set<ShoppingProduct>().AsNoTracking().FirstOrDefaultAsync(p => p.Id == shown.Id, ct) is not { DeletedAt: null } current) return;
        var categoryChanged = category != shown.Category;
        var clean = ShoppingText.Clean(name);
        if (clean.Length == 0) clean = current.Name;
        var id = ShoppingText.ProductId(clean);
        var now = SyncTime.Now(time);
        if (id == current.Id)
        {
            var data = new JsonObject();
            if (clean != current.Name) data["name"] = clean;
            if (categoryChanged && category != current.Category) data["category"] = category;
            if (data.Count == 0) return;
            var same = new List<PushEnvelope> { new(ShoppingProduct.TypeName, id, current.Version, now, false, data) };
            // A category chosen here also re-sorts the entries waiting for this product.
            if (data.ContainsKey("category"))
                same.AddRange((await db.Set<ShoppingItem>().AsNoTracking().Where(i => i.DeletedAt == null).ToListAsync(ct)).Where(i => i.CheckedAt == null && ShoppingText.ProductId(i.Name) == id)
                    .Select(i => new PushEnvelope(ShoppingItem.TypeName, i.Id, i.Version, now, false, new JsonObject { ["category"] = category })));
            await sync.PushAsync(same, PushOrigin.Local, atomic: true, ct);
            return;
        }

        var target = await db.Set<ShoppingProduct>().AsNoTracking().FirstOrDefaultAsync(p => p.Id == id, ct);
        var entries = new List<PushEnvelope>();
        if (target is { DeletedAt: null })
        {
            var later = current.LastPurchasedAt > target.LastPurchasedAt || target.LastPurchasedAt is null ? current : target;
            var data = new JsonObject
            {
                ["name"] = clean,
                ["category"] = categoryChanged ? category : target.Category ?? current.Category,
                ["purchaseCount"] = target.PurchaseCount + current.PurchaseCount,
                ["lastPurchasedAt"] = JsonFields.Value(later.LastPurchasedAt),
                ["lastStoreId"] = later.LastStoreId?.ToString(),
            };
            if (target.Icon is null && current.Icon is not null) data["icon"] = current.Icon;
            entries.Add(new(ShoppingProduct.TypeName, id, target.Version, now, false, data));
        }
        else
            entries.Add(new(ShoppingProduct.TypeName, id, target?.Version, now, false, new JsonObject
            {
                ["createdAt"] = JsonFields.Value(now), ["name"] = clean, ["category"] = categoryChanged ? category : current.Category,
                ["purchaseCount"] = current.PurchaseCount, ["lastPurchasedAt"] = JsonFields.Value(current.LastPurchasedAt),
                ["lastStoreId"] = current.LastStoreId?.ToString(), ["icon"] = current.Icon,
            }));
        entries.Add(new(ShoppingProduct.TypeName, current.Id, current.Version, now, true, null));
        var open = await db.Set<ShoppingItem>().AsNoTracking().Where(i => i.DeletedAt == null && i.CheckedAt == null).ToListAsync(ct);
        // The list holds a product once: if the new name is already waiting, the moved entries go.
        var waiting = open.Any(i => ShoppingText.ProductId(i.Name) == id);
        entries.AddRange(open.Where(i => ShoppingText.ProductId(i.Name) == current.Id).Select(i => waiting
            ? new PushEnvelope(ShoppingItem.TypeName, i.Id, i.Version, now, true, null)
            : new PushEnvelope(ShoppingItem.TypeName, i.Id, i.Version, now, false, Moved())));
        // A category chosen here also re-sorts the entries already waiting under the new name.
        if (categoryChanged)
            entries.AddRange(open.Where(i => ShoppingText.ProductId(i.Name) == id)
                .Select(i => new PushEnvelope(ShoppingItem.TypeName, i.Id, i.Version, now, false, new JsonObject { ["category"] = category })));
        await sync.PushAsync(entries, PushOrigin.Local, atomic: true, ct);

        JsonObject Moved() => categoryChanged ? new() { ["name"] = clean, ["category"] = category } : new() { ["name"] = clean };
    }

    /// <summary>Tombstone (undo with <see cref="RestoreProductAsync"/>); it comes back on its own when the name is added again.</summary>
    public async Task DeleteProductAsync(Guid id, CancellationToken ct = default) => await SetProductDeletedAsync(id, true, ct);

    public async Task RestoreProductAsync(Guid id, CancellationToken ct = default) => await SetProductDeletedAsync(id, false, ct);

    private async Task SetProductDeletedAsync(Guid id, bool deleted, CancellationToken ct)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        if (await db.Set<ShoppingProduct>().AsNoTracking().FirstOrDefaultAsync(p => p.Id == id, ct) is not { } product) return;
        if (deleted == product.DeletedAt is not null) return;
        await sync.PushAsync([new PushEnvelope(ShoppingProduct.TypeName, id, product.Version, SyncTime.Now(time), deleted, deleted ? null : [])], PushOrigin.Local, ct: ct);
    }

    public async Task<Guid> CreateStoreAsync(string name, string? color = null, CancellationToken ct = default)
    {
        var stores = await ListStoresAsync(ct);
        var id = Guid.CreateVersion7();
        var now = SyncTime.Now(time);
        await sync.PushAsync([new PushEnvelope(ShoppingStore.TypeName, id, null, now, false, new JsonObject
        {
            ["createdAt"] = JsonFields.Value(now), ["name"] = name.Trim(), ["color"] = color,
            ["position"] = stores.Count == 0 ? 0 : stores.Max(s => s.Position) + 1,
        })], PushOrigin.Local, atomic: true, ct);
        return id;
    }

    /// <summary>New order of the shops, in one push.</summary>
    public async Task ReorderStoresAsync(IReadOnlyList<Guid> order, CancellationToken ct = default)
    {
        var stores = (await ListStoresAsync(ct)).ToDictionary(s => s.Id);
        var now = SyncTime.Now(time);
        var entries = order.Select((id, i) => (id, i)).Where(x => stores.TryGetValue(x.id, out var s) && s.Position != x.i)
            .Select(x => new PushEnvelope(ShoppingStore.TypeName, x.id, stores[x.id].Version, now, false, new JsonObject { ["position"] = x.i }))
            .ToList();
        if (entries.Count > 0) await sync.PushAsync(entries, PushOrigin.Local, ct: ct);
    }

    public async Task UpdateStoreAsync(Guid id, string? name = null, string? color = null, double? position = null, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        if (await db.Set<ShoppingStore>().AsNoTracking().FirstOrDefaultAsync(s => s.Id == id, ct) is not { } store) return;
        var data = new JsonObject();
        if (name is not null && name.Trim() is { Length: > 0 } n && n != store.Name) data["name"] = n;
        if (color is not null && color != store.Color) data["color"] = color;
        if (position is not null && position != store.Position) data["position"] = position;
        if (data.Count == 0) return;
        await sync.PushAsync([new PushEnvelope(ShoppingStore.TypeName, id, store.Version, SyncTime.Now(time), false, data)], PushOrigin.Local, ct: ct);
    }

    /// <summary>Tombstone; items of the shop then count as "any shop" until it is restored.</summary>
    public async Task DeleteStoreAsync(Guid id, CancellationToken ct = default) => await SetStoreDeletedAsync(id, true, ct);

    public async Task RestoreStoreAsync(Guid id, CancellationToken ct = default) => await SetStoreDeletedAsync(id, false, ct);

    private async Task SetStoreDeletedAsync(Guid id, bool deleted, CancellationToken ct)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        if (await db.Set<ShoppingStore>().AsNoTracking().FirstOrDefaultAsync(s => s.Id == id, ct) is not { } store) return;
        await sync.PushAsync([new PushEnvelope(ShoppingStore.TypeName, id, store.Version, SyncTime.Now(time), deleted, deleted ? null : [])], PushOrigin.Local, ct: ct);
    }
}
