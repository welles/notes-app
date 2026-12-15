using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Notes.Core.Capture;
using Notes.Core.Modules;
using Notes.Core.Sync;
using Notes.Core.Trash;

namespace Notes.Modules.Stickies;

public sealed class StickiesModule : IModule
{
    public const string ModuleKey = "stickies";

    public string Key => ModuleKey;
    public string DisplayName => "Stickies";

    /// <summary>The stickies app's icon: a sticky note with a folded corner.</summary>
    public static readonly string AppIcon = Notes.Core.Modules.AppIcon.FromLauncher(
        "<path fill=\"#FFD54F\" d=\"M32,30h44a4,4 0,0 1,4 4v28L62,80H32a4,4 0,0 1,-4 -4V34a4,4 0,0 1,4 -4z\"/>"
        + "<path fill=\"#F9A825\" d=\"M80,62H66a4,4 0,0 0,-4 4v14z\"/>"
        + "<path fill=\"none\" stroke=\"#6D4C00\" stroke-width=\"4\" stroke-linecap=\"round\" d=\"M38,44h32M38,54h32M38,64h16\"/>");

    public ModuleNavigation Navigation { get; } = new("Stickies", "/stickies", AppIcon);

    public void ConfigureServices(IServiceCollection services)
    {
        services.AddSingleton<ISyncHandler, StickySyncHandler>();
        services.AddSingleton<ICaptureTarget, StickyCaptureTarget>();
        services.AddSingleton<StickyService>();
        services.AddSingleton<Notes.Core.Web.ICaptureEditor, StickyCaptureEditor>();
        services.AddSingleton<Notes.Core.Images.IImageReferences, StickyImages>();
        // An empty sticky (e.g. one taken off the desktop unwritten) is not worth keeping.
        services.AddTrash<Sticky>(ModuleKey, "Sticky", s => string.IsNullOrWhiteSpace(s.Title) ? TrashExtensions.FirstLine(s.Content) : s.Title!,
            s => (s.Title != null && s.Title.Trim() != "") || s.Content.Trim() != "");
    }

    public void ConfigureModel(ModelBuilder modelBuilder) => modelBuilder.ApplyConfiguration(new StickyConfiguration());
}
