using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Notes.Core.Modules;
using Notes.Core.Sync;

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
        services.AddSingleton<ShoppingIconPainter>();
        services.AddHostedService<ShoppingIconPainterService>();
    }

    public void ConfigureModel(ModelBuilder modelBuilder)
    {
        modelBuilder.ApplyConfiguration(new ShoppingItemConfiguration());
        modelBuilder.ApplyConfiguration(new ShoppingProductConfiguration());
        modelBuilder.ApplyConfiguration(new ShoppingStoreConfiguration());
    }
}
