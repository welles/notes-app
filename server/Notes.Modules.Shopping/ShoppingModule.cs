using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Notes.Core.Ai;
using Notes.Core.Modules;
using Notes.Core.Sync;
using Notes.Core.Trash;

namespace Notes.Modules.Shopping;

/// <summary>The shopping list. Works without contexts: there is one list, one product catalogue and one set of shops.</summary>
public sealed class ShoppingModule : IModule
{
    public const string ModuleKey = "shopping";

    public string Key => ModuleKey;
    public string DisplayName => "Einkauf";

    /// <summary>The shopping app's icon: a basket.</summary>
    public static readonly string AppIcon = Notes.Core.Modules.AppIcon.FromLauncher(
        "<path fill=\"none\" stroke=\"#2E7D32\" stroke-width=\"5\" stroke-linecap=\"round\" d=\"M42,46 L50,30 M66,46 L58,30\"/>"
        + "<path fill=\"#66BB6A\" d=\"M28,46h52a3,3 0,0 1,2.9 3.8l-6.6,24A4,4 0,0 1,72.4 77H35.6a4,4 0,0 1,-3.9 -3.2l-6.6,-24A3,3 0,0 1,28 46z\"/>"
        + "<path fill=\"none\" stroke=\"#1B5E20\" stroke-width=\"4\" stroke-linecap=\"round\" d=\"M42,56v12M54,56v12M66,56v12\"/>");

    public ModuleNavigation Navigation { get; } = new("Einkauf", "/shopping", AppIcon);

    public string? ContextType => null;

    public IReadOnlyList<ModuleSubpage> Subpages { get; } = [new("shopping/stores", "Läden", "/shopping"), new("shopping/products", "Produkte", "/shopping")];

    public void ConfigureServices(IServiceCollection services)
    {
        services.AddSingleton<ISyncHandler, ShoppingItemSyncHandler>();
        services.AddSingleton<ISyncHandler, ShoppingProductSyncHandler>();
        services.AddSingleton<ISyncHandler, ShoppingStoreSyncHandler>();
        services.AddSingleton<ShoppingService>();
        services.AddHostedService<ShoppingTripService>();
        services.AddSingleton<ShoppingClassifier>();
        services.AddHostedService<ShoppingClassifierService>();
        services.AddIconPainter<ShoppingIconPainter>();
        // A checked item that left the list was bought, not deleted.
        // The list holds a product once: an entry whose product is waiting again stays in the trash.
        services.AddTrash<ShoppingItem>(ModuleKey, "Eintrag", i => i.Name, i => i.CheckedAt == null, i => i.Quantity, blocked: async (db, item, ct) =>
            (await db.Set<ShoppingItem>().AsNoTracking().Where(i => i.DeletedAt == null && i.CheckedAt == null).Select(i => i.Name).ToListAsync(ct))
                .Any(name => ShoppingText.ProductId(name) == ShoppingText.ProductId(item.Name))
                ? $"{item.Name} steht schon auf der Liste" : null);
        services.AddTrash<ShoppingProduct>(ModuleKey, "Produkt", p => p.Name, icon: p => p.Icon);
        services.AddTrash<ShoppingStore>(ModuleKey, "Laden", s => s.Name);
    }

    public void ConfigureModel(ModelBuilder modelBuilder)
    {
        modelBuilder.ApplyConfiguration(new ShoppingItemConfiguration());
        modelBuilder.ApplyConfiguration(new ShoppingProductConfiguration());
        modelBuilder.ApplyConfiguration(new ShoppingStoreConfiguration());
    }
}
