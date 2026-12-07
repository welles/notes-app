using Notes.Core.Contexts;
using Notes.Core.Sync;

namespace Notes.Core.Web;

/// <summary>
/// The active context of this browser (per Blazor circuit), one per context type. Device-local state – never synchronized.
/// Everything the web shows and captures refers to the active context of the current module's context type.
/// <see cref="Current"/> and <see cref="Id"/> refer to <c>core.context</c>.
/// </summary>
public sealed class ActiveContext(SyncHandlerRegistry handlers)
{
    /// <summary>Cookie holding this browser's active context of a type; <c>core.context</c> keeps its original name.</summary>
    public static string CookieName(string contextType) =>
        contextType == Context.TypeName ? "notes-context" : $"notes-context-{contextType}";

    private readonly Dictionary<string, ContextEntity> _byType = new(StringComparer.Ordinal);

    public ContextEntity? Current => Get(Context.TypeName);

    public Guid Id => IdOf(Context.TypeName);

    public ContextEntity? Get(string contextType) => _byType.GetValueOrDefault(contextType);

    /// <summary>Id of the active context of <paramref name="contextType"/>, its default context if none is set yet.</summary>
    public Guid IdOf(string contextType) => Get(contextType)?.Id ?? handlers.GetContextType(contextType).DefaultId;

    /// <summary>Fired whenever the active context of any type changes (also on rename / recolour).</summary>
    public event Func<Task>? Changed;

    public async Task SetAsync(ContextEntity context)
    {
        var type = SyncEntityTypeAttribute.Of(context.GetType());
        var current = Get(type);
        var changed = current?.Id != context.Id || current?.Name != context.Name || current?.Color != context.Color;
        _byType[type] = context;
        if (changed && Changed is { } handler)
            foreach (var h in handler.GetInvocationList().Cast<Func<Task>>()) await h();
    }
}
