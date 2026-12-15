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

    /// <summary>The ideas app's icon: a thought bubble with a spark cut out.</summary>
    public static readonly string AppIcon = Notes.Core.Modules.AppIcon.FromLauncher(
        "<path fill=\"#8E24AA\" fill-rule=\"evenodd\" d=\"M43.68,63.89 A12.9,12.9 0 0,1 43.56,38.09 A12.9,12.9 0 0,1 68.62,42.69 A11.18,11.18 0 0,1 64.01,64.56 A11.18,11.18 0 0,1 43.68,63.89 Z M54,40.67 C52.39,48.84 51.42,49.81 43.25,51.42 C51.42,53.03 52.39,54 54,62.17 C55.61,54 56.58,53.03 64.75,51.42 C56.58,49.81 55.61,48.84 54,40.67 Z\"/>"
        + "<path fill=\"#8E24AA\" d=\"M34.65,69.91 a3.87,3.87 0 1,0 7.74,0 a3.87,3.87 0 1,0 -7.74,0 Z M30.78,75.93 a2.58,2.58 0 1,0 5.16,0 a2.58,2.58 0 1,0 -5.16,0 Z\"/>");

    public ModuleNavigation Navigation { get; } = new("Ideen", "/ideas", AppIcon);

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
