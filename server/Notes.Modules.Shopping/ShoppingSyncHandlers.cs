using System.Text.Json.Nodes;
using Notes.Core.Sync;

namespace Notes.Modules.Shopping;

/// <summary>
/// Last-write-wins for all shopping types (a lost edit of a list entry is not worth a conflict copy), except that a write
/// made on an old copy cannot unlearn what it had not seen (see <see cref="ParseStale"/>).
/// </summary>
public sealed class ShoppingItemSyncHandler : SyncHandler<ShoppingItem>
{
    public override Type DataSchema => typeof(ShoppingItemData);

    protected override IReadOnlyCollection<string> Fields { get; } = ["name", "quantity", "category", "emoji", "storeId", "checkedAt"];

    protected override string? Invalid(ShoppingItem e) => ShoppingFields.Named(e.Name);

    protected override void Write(ShoppingItem e, JsonObject data)
    {
        data["name"] = e.Name;
        data["quantity"] = e.Quantity;
        data["category"] = e.Category;
        data["emoji"] = e.Emoji;
        data["storeId"] = e.StoreId?.ToString();
        data["checkedAt"] = JsonFields.Value(e.CheckedAt);
    }

    protected override Action<ShoppingItem> Parse(JsonObject data)
    {
        var name = ShoppingFields.Text(data, "name");
        var quantity = ShoppingFields.OptionalText(data, "quantity");
        var category = ShoppingFields.OptionalText(data, "category");
        var emoji = ShoppingFields.OptionalText(data, "emoji");
        var store = ShoppingFields.OptionalGuid(data, "storeId");
        var checkedAt = ShoppingFields.OptionalTime(data, "checkedAt");
        return e =>
        {
            if (name.Present) e.Name = name.Value;
            if (quantity.Present) e.Quantity = quantity.Value;
            if (category.Present) e.Category = category.Value;
            if (emoji.Present) e.Emoji = emoji.Value;
            if (store.Present) e.StoreId = store.Value;
            if (checkedAt.Present) e.CheckedAt = checkedAt.Value;
        };
    }

    /// <summary>
    /// Apps send the whole entry. One that had not seen the category and emoji filled in meanwhile (by the AI or the
    /// web) sends them empty: that must not clear them.
    /// </summary>
    protected override Action<ShoppingItem> ParseStale(JsonObject data)
    {
        var apply = Parse(data);
        return e =>
        {
            if (e.DeletedAt is not null)
            {
                apply(e);
                return;
            }
            var (name, category, emoji) = (e.Name, e.Category, e.Emoji);
            apply(e);
            // Renamed: the old product's values do not fit the new name (the AI fills in what is empty).
            if (ShoppingText.ProductId(e.Name) != ShoppingText.ProductId(name)) return;
            e.Category ??= category;
            e.Emoji ??= emoji;
        };
    }
}

/// <summary>
/// A product is what all devices learned about one name. A write that was not made on the stored version (an app that
/// created the product offline while it already existed, or counted a purchase on an old copy) must not unlearn anything:
/// the count and the last purchase only move forward, and an empty category, emoji or icon does not clear a known one.
/// </summary>
public sealed class ShoppingProductSyncHandler : SyncHandler<ShoppingProduct>
{
    public override Type DataSchema => typeof(ShoppingProductData);

    protected override IReadOnlyCollection<string> Fields { get; } = ["name", "category", "emoji", "purchaseCount", "lastPurchasedAt", "lastStoreId", "icon"];

    protected override string? Invalid(ShoppingProduct e) =>
        e.IconRejected ? "'icon' must be an SVG icon (viewBox 0 0 64 64, basic shapes only, at most 8 KB)." : ShoppingFields.Named(e.Name);

    protected override void Write(ShoppingProduct e, JsonObject data)
    {
        data["name"] = e.Name;
        data["category"] = e.Category;
        data["emoji"] = e.Emoji;
        data["purchaseCount"] = e.PurchaseCount;
        data["lastPurchasedAt"] = JsonFields.Value(e.LastPurchasedAt);
        data["lastStoreId"] = e.LastStoreId?.ToString();
        data["icon"] = e.Icon;
    }

    protected override Action<ShoppingProduct> Parse(JsonObject data) => Parse(data, stored: false);

    /// <summary>What is stored was checked when it came in: a later, stricter allowlist must not lock the product.</summary>
    protected override Action<ShoppingProduct> ParseStored(JsonObject data) => Parse(data, stored: true);

    private static Action<ShoppingProduct> Parse(JsonObject data, bool stored)
    {
        var name = ShoppingFields.Text(data, "name");
        var category = ShoppingFields.OptionalText(data, "category");
        var emoji = ShoppingFields.OptionalText(data, "emoji");
        var hasCount = JsonFields.Has(data, "purchaseCount", out var countNode);
        var count = hasCount && countNode is not null ? ShoppingFields.Count(countNode, "purchaseCount") : 0;
        var last = ShoppingFields.OptionalTime(data, "lastPurchasedAt");
        var store = ShoppingFields.OptionalGuid(data, "lastStoreId");
        var icon = ShoppingFields.OptionalText(data, "icon");
        // Apps may push icons too: stored only in the sanitised form, anything else is refused (Invalid). Apps send the
        // whole product, so the icon they got from here passes unchanged even if the allowlist has become stricter since.
        var cleanIcon = icon.Value is null || stored ? icon.Value : ShoppingIconSvg.Sanitize(icon.Value);
        return e =>
        {
            if (name.Present) e.Name = name.Value;
            if (category.Present) e.Category = category.Value;
            if (emoji.Present) e.Emoji = emoji.Value;
            if (hasCount) e.PurchaseCount = count;
            if (last.Present) e.LastPurchasedAt = last.Value;
            if (store.Present) e.LastStoreId = store.Value;
            if (!icon.Present || icon.Value == e.Icon) return;
            if (icon.Value is not null && cleanIcon is null) e.IconRejected = true;
            else e.Icon = cleanIcon;
        };
    }

    protected override Action<ShoppingProduct> ParseStale(JsonObject data)
    {
        var apply = Parse(data);
        return e =>
        {
            // A tombstone has nothing to keep: whoever brings it back starts it afresh.
            if (e.DeletedAt is not null)
            {
                apply(e);
                return;
            }
            var (name, category, emoji, count, last, store, icon) = (e.Name, e.Category, e.Emoji, e.PurchaseCount, e.LastPurchasedAt, e.LastStoreId, e.Icon);
            apply(e);
            e.Name = name;
            e.Category ??= category;
            e.Emoji ??= emoji;
            // Icons come from the server: an old copy can neither clear one nor bring back one that was cleared for redrawing.
            // Its icon is dropped anyway, so one the allowlist no longer takes must not cost the rest (a purchase).
            e.Icon = icon;
            e.IconRejected = false;
            e.PurchaseCount = Math.Max(e.PurchaseCount, count);
            if (last is not null && !(e.LastPurchasedAt > last)) (e.LastPurchasedAt, e.LastStoreId) = (last, store);
        };
    }
}

public sealed class ShoppingStoreSyncHandler : SyncHandler<ShoppingStore>
{
    public override Type DataSchema => typeof(ShoppingStoreData);

    protected override IReadOnlyCollection<string> Fields { get; } = ["name", "color", "position"];

    protected override string? Invalid(ShoppingStore e) => ShoppingFields.Named(e.Name);

    protected override void Write(ShoppingStore e, JsonObject data)
    {
        data["name"] = e.Name;
        data["color"] = e.Color;
        data["position"] = e.Position;
    }

    protected override Action<ShoppingStore> Parse(JsonObject data)
    {
        var name = ShoppingFields.Text(data, "name");
        var color = ShoppingFields.OptionalText(data, "color");
        var hasPos = JsonFields.Has(data, "position", out var posNode);
        var position = hasPos && posNode is not null ? JsonFields.Double(posNode, "position") : 0;
        return e =>
        {
            if (name.Present) e.Name = name.Value;
            if (color.Present) e.Color = color.Value;
            if (hasPos) e.Position = position;
        };
    }
}

/// <summary>Field parsing: validate first, assign later. Empty strings count as null for optional text.</summary>
internal static class ShoppingFields
{
    public readonly record struct Field<T>(bool Present, T Value);

    /// <summary>Required text: when sent, it must not be empty.</summary>
    public static Field<string> Text(JsonObject data, string name)
    {
        if (!JsonFields.Has(data, name, out var n)) return new(false, "");
        return JsonFields.String(n, name) is { } s && !string.IsNullOrWhiteSpace(s) ? new(true, s) : throw new SyncDataException($"'{name}' must not be empty.");
    }

    /// <summary>A create has to send a name; later changes may leave it out.</summary>
    public static string? Named(string name) => string.IsNullOrWhiteSpace(name) ? "'name' is required." : null;

    public static int Count(JsonNode node, string name)
    {
        var value = JsonFields.Double(node, name);
        return value is >= 0 and <= int.MaxValue && value == Math.Floor(value) ? (int)value : throw new SyncDataException($"'{name}' must be a whole number ≥ 0.");
    }

    public static Field<string?> OptionalText(JsonObject data, string name) =>
        JsonFields.Has(data, name, out var n) ? new(true, JsonFields.String(n, name) is { Length: > 0 } s ? s : null) : new(false, null);

    public static Field<Guid?> OptionalGuid(JsonObject data, string name) =>
        JsonFields.Has(data, name, out var n) ? new(true, n is null ? null : JsonFields.Guid(n, name)) : new(false, null);

    public static Field<DateTime?> OptionalTime(JsonObject data, string name) =>
        JsonFields.Has(data, name, out var n) ? new(true, JsonFields.DateTime(n, name)) : new(false, null);
}
