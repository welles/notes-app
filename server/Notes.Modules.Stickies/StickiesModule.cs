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

    public ModuleNavigation Navigation { get; } = new("Stickies", "/stickies", MudBlazor.Icons.Material.Outlined.StickyNote2);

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
