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

    public ModuleNavigation Navigation { get; } = new("Einkauf", "/shopping", MudBlazor.Icons.Material.Outlined.ShoppingCart);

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
        services.AddTrash<ShoppingItem>(ModuleKey, "Eintrag", i => i.Name, i => i.CheckedAt == null, i => i.Quantity);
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
