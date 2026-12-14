using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Notes.Core.Ai;
using Notes.Core.Capture;
using Notes.Core.Contexts;
using Notes.Core.Data;
using Notes.Core.Images;
using Notes.Core.Modules;
using Notes.Core.Sync;
using Notes.Core.Trash;

namespace Notes.Modules.Ideas;

/// <summary>Ideas ("Ideen"): documents from a half sentence to a spec, in contexts of their own (<see cref="IdeaContext"/>).</summary>
public sealed class IdeasModule : IModule
{
    public const string ModuleKey = "ideas";

    public string Key => ModuleKey;
    public string DisplayName => "Ideen";

    public ModuleNavigation Navigation { get; } = new("Ideen", "/ideas", MudBlazor.Icons.Material.Outlined.Lightbulb);

    public string? ContextType => IdeaContext.TypeName;

    public IReadOnlyList<ModuleSubpage> Subpages { get; } = [new("ideas/archive", "Archiv", "/ideas"), new("ideas/*", "Idee", "/ideas")];

    public void ConfigureServices(IServiceCollection services)
    {
        services.AddSingleton<ISyncHandler, IdeaContextSyncHandler>();
        services.AddSingleton<ISyncHandler, IdeaSyncHandler>();
        services.AddSingleton<ICaptureTarget, IdeaCaptureTarget>();
        services.AddSingleton<IImageReferences, IdeaImages>();
        services.AddSingleton<IImageReferences, IdeaRevisionImages>();
        services.AddSingleton<IdeasService>();
        services.AddIconPainter<IdeaIconPainter>();
        services.AddSingleton<IdeaCaptureReader>();
        services.AddHostedService<IdeaCaptureReaderService>();
        services.AddSingleton<IdeaWriter>();
        services.AddSingleton<IdeaCare>();
        services.AddHostedService<IdeaCareService>();
        services.AddTrash<Idea>(ModuleKey, "Idee", i => i.DisplayTitle, icon: i => i.Icon);
    }

    public void ConfigureModel(ModelBuilder modelBuilder)
    {
        modelBuilder.ApplyConfiguration(new ContextEntityConfiguration<IdeaContext>("ideas_context", IdeaContext.DefaultId));
        modelBuilder.ApplyConfiguration(new IdeaConfiguration());
        modelBuilder.ApplyConfiguration(new IdeaRevisionConfiguration());
    }
}

/// <summary>Idea texts may show uploaded images; tombstones count too (see <c>StickyImages</c>).</summary>
internal sealed class IdeaImages : IImageReferences
{
    public IQueryable<string?> Texts(NotesDbContext db) => db.Set<Idea>().Select(i => i.Content + "\n" + (i.ExtraJson ?? ""));
}

/// <summary>An old version can be brought back: the images it shows stay as long as it does.</summary>
internal sealed class IdeaRevisionImages : IImageReferences
{
    public IQueryable<string?> Texts(NotesDbContext db) => db.Set<IdeaRevision>().Select(r => r.Content);
}
