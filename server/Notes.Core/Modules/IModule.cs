using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;

namespace Notes.Core.Modules;

/// <summary>
/// The single place where a module plugs into the host: services (incl. sync handlers and capture targets)
/// and its entities in the shared DbContext. A module only depends on Notes.Core, never on another module.
/// </summary>
public interface IModule
{
    /// <summary>Short technical key, also used as table prefix and API route segment (e.g. <c>stickies</c>).</summary>
    string Key { get; }

    string DisplayName { get; }

    /// <summary>Entry in the app shell's navigation (web). <c>Href</c> is a page of the module's Razor components.</summary>
    ModuleNavigation Navigation { get; }

    /// <summary>
    /// Context type the module works in (entity type name of a <see cref="Contexts.ContextEntity"/>): the shared
    /// <c>core.context</c> by default, a module's own one (e.g. <c>tasks.context</c>), or null for a module without
    /// contexts – its pages then show no context switcher and no quick capture.
    /// </summary>
    string? ContextType => Contexts.Context.TypeName;

    /// <summary>Pages below the module's own page, shown with a back arrow and a title instead of the context switcher.</summary>
    IReadOnlyList<ModuleSubpage> Subpages => [];

    void ConfigureServices(IServiceCollection services);

    /// <summary>Adds the module's entities (typically via <c>ApplyConfiguration</c>).</summary>
    void ConfigureModel(ModelBuilder modelBuilder);
}

public static class ModuleExtensions
{
    /// <summary>Whether the module works in an active context (of its <see cref="IModule.ContextType"/>).</summary>
    public static bool UsesContexts(this IModule module) => module.ContextType is not null;
}

/// <summary>The set of modules composed into this host.</summary>
public sealed class ModuleSet(IEnumerable<IModule> modules)
{
    public IReadOnlyList<IModule> Modules { get; } = modules.ToList();

    /// <summary>Identifies the EF model (different module sets, e.g. in tests, need different models).</summary>
    public string ModelKey => string.Join(",", Modules.Select(m => m.GetType().FullName));
}

/// <summary>Navigation entry of a module. <c>Icon</c> is an SVG path/markup string (e.g. a MudBlazor icon).</summary>
public sealed record ModuleNavigation(string Title, string Href, string Icon);

/// <summary>
/// A page of a module below its main page: <c>Path</c> without leading slash (e.g. <c>shopping/stores</c>), where the back
/// arrow goes. A path ending in <c>/*</c> stands for every page below (e.g. <c>ideas/*</c> for one idea's page); the first
/// subpage that matches counts, so exact ones go before it.
/// </summary>
public sealed record ModuleSubpage(string Path, string Title, string Back)
{
    public bool Matches(string path) =>
        Path == path || (Path.EndsWith("/*", StringComparison.Ordinal) && path.Length > Path.Length - 1 && path.StartsWith(Path[..^1], StringComparison.Ordinal));
}
