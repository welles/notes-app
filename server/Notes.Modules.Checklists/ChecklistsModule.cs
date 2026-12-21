using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Notes.Core.Contexts;
using Notes.Core.Modules;
using Notes.Core.Sync;
using Notes.Core.Trash;

namespace Notes.Modules.Checklists;

/// <summary>Checklists ("Checklisten"): templates to start runs from and tick off, in contexts of their own (<see cref="ChecklistContext"/>).</summary>
public sealed class ChecklistsModule : IModule
{
    public const string ModuleKey = "checklists";

    public string Key => ModuleKey;
    public string DisplayName => "Checklisten";

    /// <summary>The checklists app's icon: a clipboard with two ticked lines.</summary>
    public static readonly string AppIcon = Notes.Core.Modules.AppIcon.FromLauncher(
        "<path fill=\"none\" stroke=\"#00897B\" stroke-width=\"5\" stroke-linejoin=\"round\" d=\"M38,34 h32 a4,4 0 0,1 4,4 v38 a4,4 0 0,1 -4,4 h-32 a4,4 0 0,1 -4,-4 v-38 a4,4 0 0,1 4,-4 Z\"/>"
        + "<path fill=\"#00897B\" d=\"M46,29 h16 a3,3 0 0,1 3,3 v5 h-22 v-5 a3,3 0 0,1 3,-3 Z\"/>"
        + "<path fill=\"none\" stroke=\"#00897B\" stroke-width=\"4.5\" stroke-linecap=\"round\" stroke-linejoin=\"round\" d=\"M41,51 l4,4 l7,-8 M41,67 l4,4 l7,-8 M58,52 h9 M58,68 h9\"/>");

    public ModuleNavigation Navigation { get; } = new("Checklisten", "/checklists", AppIcon);

    public string? ContextType => ChecklistContext.TypeName;

    public IReadOnlyList<ModuleSubpage> Subpages { get; } =
        [new("checklists/templates/*", "Vorlage", "/checklists"), new("checklists/runs/*", "Lauf", "/checklists")];

    public void ConfigureServices(IServiceCollection services)
    {
        services.AddSingleton<ISyncHandler, ChecklistContextSyncHandler>();
        services.AddSingleton<ISyncHandler, ChecklistTemplateSyncHandler>();
        services.AddSingleton<ISyncHandler, ChecklistRunSyncHandler>();
        services.AddSingleton<ISyncHandler, ChecklistSectionSyncHandler>();
        services.AddSingleton<ISyncHandler, ChecklistItemSyncHandler>();
        services.AddSingleton<ChecklistsService>();
        services.AddSingleton<ChecklistCleanup>();
        services.AddHostedService<ChecklistCleanupService>();
        services.AddTrash<ChecklistTemplate>(ModuleKey, "Vorlage", t => t.Title, icon: t => t.Icon);
        services.AddTrash<ChecklistRun>(ModuleKey, "Lauf", r => r.Title, icon: r => r.Icon);
    }

    public void ConfigureModel(ModelBuilder modelBuilder)
    {
        modelBuilder.ApplyConfiguration(new ContextEntityConfiguration<ChecklistContext>("checklists_context", ChecklistContext.DefaultId));
        modelBuilder.ApplyConfiguration(new ChecklistTemplateConfiguration());
        modelBuilder.ApplyConfiguration(new ChecklistRunConfiguration());
        modelBuilder.ApplyConfiguration(new ChecklistSectionConfiguration());
        modelBuilder.ApplyConfiguration(new ChecklistItemConfiguration());
    }
}
