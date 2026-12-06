using System.ComponentModel;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Metadata.Builders;
using Notes.Core.Sync;

namespace Notes.Modules.Shopping;

/// <summary>An entry on the shopping list. Entity type <c>shopping.item</c>. Not in a context: there is one list.</summary>
[SyncEntityType(TypeName)]
public sealed class ShoppingItem : SyncEntity
{
    public const string TypeName = "shopping.item";

    public string Name { get; set; } = "";

    /// <summary>Free text such as "2" or "500 g".</summary>
    public string? Quantity { get; set; }

    /// <summary>One of <see cref="ShoppingCategories"/>, null = none yet. Unknown keys are kept and shown as none.</summary>
    public string? Category { get; set; }

    public string? Emoji { get; set; }

    /// <summary>Null = any shop.</summary>
    public Guid? StoreId { get; set; }

    /// <summary>In the trolley since; null = still to buy.</summary>
    public DateTime? CheckedAt { get; set; }
}

/// <summary>
/// What has been bought before: remembers category and emoji and feeds the suggestions. Entity type <c>shopping.product</c>.
/// The id is derived from the name (<see cref="ShoppingText.ProductId"/>), so every device arrives at the same product.
/// </summary>
[SyncEntityType(TypeName)]
public sealed class ShoppingProduct : SyncEntity
{
    public const string TypeName = "shopping.product";

    public string Name { get; set; } = "";
    public string? Category { get; set; }
    public string? Emoji { get; set; }
    public int PurchaseCount { get; set; }
    public DateTime? LastPurchasedAt { get; set; }
    public Guid? LastStoreId { get; set; }

    /// <summary>Drawn once by the AI (<see cref="ShoppingIconPainter"/>), sanitised SVG (<see cref="ShoppingIconSvg"/>); null = show the emoji.</summary>
    public string? Icon { get; set; }

    /// <summary>A write brought an icon that is not allowed (checked in <see cref="ShoppingProductSyncHandler"/>, not stored).</summary>
    [System.ComponentModel.DataAnnotations.Schema.NotMapped]
    internal bool IconRejected { get; set; }
}

/// <summary>A shop. Entity type <c>shopping.store</c>.</summary>
[SyncEntityType(TypeName)]
public sealed class ShoppingStore : SyncEntity
{
    public const string TypeName = "shopping.store";

    public string Name { get; set; } = "";

    /// <summary>Accent colour name (<see cref="Notes.Core.Web.NoteColors"/>); unknown values are kept.</summary>
    public string? Color { get; set; }

    public double Position { get; set; }
}

internal sealed class ShoppingItemConfiguration : IEntityTypeConfiguration<ShoppingItem>
{
    public void Configure(EntityTypeBuilder<ShoppingItem> e)
    {
        e.ToTable("shopping_item");
        e.HasIndex(x => new { x.DeletedAt, x.CheckedAt });
    }
}

internal sealed class ShoppingProductConfiguration : IEntityTypeConfiguration<ShoppingProduct>
{
    public void Configure(EntityTypeBuilder<ShoppingProduct> e) => e.ToTable("shopping_product");
}

internal sealed class ShoppingStoreConfiguration : IEntityTypeConfiguration<ShoppingStore>
{
    public void Configure(EntityTypeBuilder<ShoppingStore> e) => e.ToTable("shopping_store");
}

/// <summary><c>data</c> of <c>shopping.item</c> (API documentation).</summary>
[Description("data of entity type shopping.item")]
public sealed record ShoppingItemData(
    Guid Id, DateTime CreatedAt, DateTime ModifiedAt, DateTime? DeletedAt, long Version,
    string Name,
    [property: Description("Free text such as \"2\" or \"500 g\", null if none.")] string? Quantity,
    [property: Description("Category key (produce, bakery, dairy, meat, frozen, pantry, baking, breakfast, sweets, drinks, drugstore, household), none for deliberately none, or null while undecided (the server may fill it in). Unknown keys must be preserved and shown as none.")] string? Category,
    [property: Description("One emoji, or null.")] string? Emoji,
    [property: Description("shopping.store the item is for, null = any shop. An unknown or deleted store counts as none.")] Guid? StoreId,
    [property: Description("When it was checked off (in the trolley), null = still to buy.")] DateTime? CheckedAt) : SyncDataBase(Id, CreatedAt, ModifiedAt, DeletedAt, Version);

/// <summary><c>data</c> of <c>shopping.product</c> (API documentation).</summary>
[Description("data of entity type shopping.product. id is the UUIDv5 of the normalised name (NFC, trimmed, whitespace collapsed, lower case) in namespace 7566c10e-064b-4eff-a3a0-2ba5474a3cd6.")]
public sealed record ShoppingProductData(
    Guid Id, DateTime CreatedAt, DateTime ModifiedAt, DateTime? DeletedAt, long Version,
    string Name,
    [property: Description("Category key or null, see shopping.item.")] string? Category,
    string? Emoji,
    [property: Description("How often it was bought (completed shopping trips).")] int PurchaseCount,
    DateTime? LastPurchasedAt,
    Guid? LastStoreId,
    [property: Description("Icon as SVG: root svg with viewBox 0 0 64 64; only svg, g, defs, path, circle, ellipse, rect, polygon, polyline, line, linearGradient, radialGradient, stop with geometry and paint attributes; paint references only local url(#id); at most 8 KB. Anything else is rejected. Null = show the emoji. Drawn by the server; set it to null to have it drawn again.")] string? Icon) : SyncDataBase(Id, CreatedAt, ModifiedAt, DeletedAt, Version);

/// <summary><c>data</c> of <c>shopping.store</c> (API documentation).</summary>
[Description("data of entity type shopping.store")]
public sealed record ShoppingStoreData(
    Guid Id, DateTime CreatedAt, DateTime ModifiedAt, DateTime? DeletedAt, long Version,
    string Name,
    [property: Description("Accent colour (yellow, green, blue, pink, purple, orange, gray) or null. Unknown values must be preserved.")] string? Color,
    [property: Description("Ascending manual order.")] double Position) : SyncDataBase(Id, CreatedAt, ModifiedAt, DeletedAt, Version);
