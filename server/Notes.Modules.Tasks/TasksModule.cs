using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Notes.Core.Ai;
using Notes.Core.Contexts;
using Notes.Core.Modules;
using Notes.Core.Sync;
using Notes.Core.Trash;

namespace Notes.Modules.Tasks;

/// <summary>Tasks ("Aufgaben"), in contexts of their own (<see cref="TaskContext"/>).</summary>
public sealed class TasksModule : IModule
{
    public const string ModuleKey = "tasks";

    public string Key => ModuleKey;
    public string DisplayName => "Aufgaben";

    /// <summary>The tasks app's icon: a check mark.</summary>
    public static readonly string AppIcon = Notes.Core.Modules.AppIcon.FromLauncher(
        "<path fill=\"none\" stroke=\"#3949AB\" stroke-width=\"10\" stroke-linecap=\"round\" stroke-linejoin=\"round\" d=\"M34,56 L48,70 L75,40\"/>");

    public ModuleNavigation Navigation { get; } = new("Aufgaben", "/tasks", AppIcon);

    public string? ContextType => TaskContext.TypeName;

    public IReadOnlyList<ModuleSubpage> Subpages { get; } = [new("tasks/done", "Erledigt", "/tasks"), new("tasks/places", "Orte", "/tasks")];

    public void ConfigureServices(IServiceCollection services)
    {
        services.AddSingleton<ISyncHandler, TaskContextSyncHandler>();
        services.AddSingleton<Notes.Core.Images.IImageReferences, TaskImages>();
        services.AddSingleton<ISyncHandler, TaskItemSyncHandler>();
        services.AddSingleton<ISyncHandler, TaskPlaceSyncHandler>();
        services.AddSingleton<TasksService>();
        services.AddSingleton<Notes.Core.Capture.ICaptureTarget, TaskCaptureTarget>();
        services.AddSingleton<Notes.Core.Web.IItemLinkTarget, TaskLinkTarget>();
        services.AddSingleton<TaskPlacesService>();
        services.AddSingleton<TaskCalendar>();
        services.AddSingleton<TaskRescheduler>();
        services.AddHostedService<TaskReschedulerService>();
        services.AddSingleton<TaskInputReader>();
        services.AddHostedService<TaskInputReaderService>();
        services.AddIconPainter<TaskIconPainter>();
        services.AddTrash<TaskItem>(ModuleKey, "Aufgabe", t => t.Title, icon: t => t.Icon);
        services.AddTrash<TaskPlace>(ModuleKey, "Ort", p => p.Name, detail: p => p.Address);
    }

    public void ConfigureModel(ModelBuilder modelBuilder)
    {
        modelBuilder.ApplyConfiguration(new ContextEntityConfiguration<TaskContext>("tasks_context", TaskContext.DefaultId));
        modelBuilder.ApplyConfiguration(new TaskItemConfiguration());
        modelBuilder.ApplyConfiguration(new TaskPlaceConfiguration());
    }
}
