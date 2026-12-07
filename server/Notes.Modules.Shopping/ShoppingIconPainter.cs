using System.Text.Json.Nodes;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.Logging;
using Notes.Core.Ai;
using Notes.Core.Data;
using Notes.Core.Sync;

namespace Notes.Modules.Shopping;

/// <summary>
/// Draws an icon for every product on the list that has none (see <see cref="IconPainter"/>): the subject is the product,
/// the name sent is the product's name, the icon is stored on <see cref="ShoppingProduct"/> (created if there is none yet).
/// Daily cap <c>Notes:Ai:IconsPerDay</c>.
/// </summary>
public sealed class ShoppingIconPainter(
    IDbContextFactory<NotesDbContext> dbFactory,
    SyncService sync,
    IStructuredAi ai,
    TimeProvider time,
    ILogger<ShoppingIconPainter> log,
    IConfiguration? config = null) : IconPainter(ai, time, log, config, "Notes:Ai:IconsPerDay")
{
    internal static readonly string Instructions = BuildPrompt(
        "Du zeichnest Icons für die Einträge einer Einkaufsliste, als SVG.",
        """
        - Das Symbol, das jeder sofort mit dem Produkt verbindet: lieber das Produkt selbst (Banane, Brot, Ei,
          Kaffeebohne) als eine Verpackung; eine Verpackung nur, wenn die Form sie verrät (Milchtüte, Flasche, Dose).
        """);

    private static readonly HashSet<string> Types = [ShoppingItem.TypeName, ShoppingProduct.TypeName];

    public override IReadOnlySet<string> WatchedTypes => Types;

    protected override string Prompt => Instructions;

    /// <summary>Products of the entries on the list that have no icon or one in an older style (<c>Redraw</c>), in list order.</summary>
    protected override async Task<IReadOnlyList<Candidate>> CandidatesAsync(CancellationToken ct)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var items = await db.Set<ShoppingItem>().AsNoTracking().Where(i => i.DeletedAt == null).OrderBy(i => i.CreatedAt).ToListAsync(ct);
        if (items.Count == 0) return [];
        var products = await db.Set<ShoppingProduct>().AsNoTracking().Where(p => p.DeletedAt == null)
            .Select(p => new { p.Id, p.Name, p.Version, HasIcon = p.Icon != null, Current = p.Icon != null && p.Icon.Contains(IconSvg.StyleMark) })
            .ToDictionaryAsync(p => p.Id, ct);
        return items.GroupBy(i => ShoppingText.ProductId(i.Name))
            .Select(g => (g.Key, Product: products.GetValueOrDefault(g.Key), Name: g.First().Name))
            .Where(p => p.Product is not { Current: true })
            .Select(p => new Candidate(p.Key, p.Product?.Name ?? p.Name, p.Product is { HasIcon: true }, p.Product?.Version ?? 0))
            .ToList();
    }

    /// <summary>The product's version (0 = none yet) while an entry still needs its icon (or one in today's style), else null.</summary>
    protected override async Task<long?> StillMissingAsync(Guid id, CancellationToken ct)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var product = await db.Set<ShoppingProduct>().AsNoTracking().Where(p => p.Id == id && p.DeletedAt == null)
            .Select(p => new { p.Version, p.Icon }).FirstOrDefaultAsync(ct);
        if (IconSvg.IsCurrent(product?.Icon)) return null;
        var names = await db.Set<ShoppingItem>().AsNoTracking().Where(i => i.DeletedAt == null).Select(i => i.Name).ToListAsync(ct);
        return names.Any(n => ShoppingText.ProductId(n) == id) ? product?.Version ?? 0 : null;
    }

    protected override async Task<bool> StoreAsync(Guid id, string name, string icon, CancellationToken ct)
    {
        var response = await sync.PushCurrentAsync(async token =>
        {
            await using var db = await dbFactory.CreateDbContextAsync(token);
            var stored = await db.Set<ShoppingProduct>().AsNoTracking().FirstOrDefaultAsync(p => p.Id == id, token);
            if (stored is { DeletedAt: null } && IconSvg.IsCurrent(stored.Icon)) return [];
            var now = SyncTime.Now(Time);
            if (stored is { DeletedAt: null })
                // Also over an icon in an older style. The product's own time: a real edit made after it (even offline) still wins.
                return [new PushEnvelope(ShoppingProduct.TypeName, id, stored.Version, stored.ModifiedAt, false, new JsonObject { ["icon"] = icon })];
            // No product yet (or a deleted one): only if an entry still needs it, created as the classifier does.
            var names = await db.Set<ShoppingItem>().AsNoTracking().Where(i => i.DeletedAt == null).Select(i => i.Name).ToListAsync(token);
            if (!names.Any(n => ShoppingText.ProductId(n) == id)) return [];
            return [new PushEnvelope(ShoppingProduct.TypeName, id, stored?.Version, now, false, new JsonObject
            {
                ["createdAt"] = JsonFields.Value(now), ["name"] = name, ["category"] = null,
                ["purchaseCount"] = 0, ["lastPurchasedAt"] = null, ["lastStoreId"] = null, ["icon"] = icon,
            })];
        }, ct);
        return response.Results.Any(r => r.Status == PushStatus.Accepted);
    }
}
