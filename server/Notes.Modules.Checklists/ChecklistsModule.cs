using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Notes.Core.Ai;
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

    /// <summary>The checklists app's icon: an orange clipboard with two ticked lines in white.</summary>
    public static readonly string AppIcon = Notes.Core.Modules.AppIcon.FromLauncher(
        "<rect x=\"35\" y=\"33\" width=\"38\" height=\"47\" rx=\"6\" fill=\"#EF6C00\"/>"
        + "<rect x=\"45\" y=\"28\" width=\"18\" height=\"10\" rx=\"3\" fill=\"#BF5000\"/>"
        + "<path fill=\"none\" stroke=\"#fff\" stroke-width=\"4.5\" stroke-linecap=\"round\" stroke-linejoin=\"round\" d=\"M42,51 l4,4 l7,-8 M42,67 l4,4 l7,-8 M58,52 h8 M58,68 h8\"/>");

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
        services.AddSingleton<ISyncHandler, ChecklistIconSyncHandler>();
        services.AddIconPainter<ChecklistIconPainter>();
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
        modelBuilder.ApplyConfiguration(new ChecklistIconConfiguration());
    }
}
