using Notes.Core.Contexts;

namespace Notes.Core.Sync;

public sealed class SyncHandlerRegistry
{
    private readonly Dictionary<string, ISyncHandler> _byType;

    public SyncHandlerRegistry(IEnumerable<ISyncHandler> handlers)
    {
        All = handlers.OrderBy(h => h.ApplyOrder).ToList();
        _byType = All.ToDictionary(h => h.EntityType, StringComparer.Ordinal);
        ByClrType = All.ToDictionary(h => h.ClrType);
        ContextHandlers = All.OfType<IContextSyncHandler>().ToList();
        foreach (var h in All.Where(h => h.ContextType is not null))
            if (Find(h.ContextType!) is not IContextSyncHandler)
                throw new InvalidOperationException($"{h.EntityType} is scoped to '{h.ContextType}', which is no registered context type.");
    }

    /// <summary>Handlers of all context types (<c>core.context</c> and those modules keep for themselves).</summary>
    public IReadOnlyList<IContextSyncHandler> ContextHandlers { get; }

    public IContextSyncHandler GetContextType(string contextType) =>
        Find(contextType) as IContextSyncHandler ?? throw new InvalidOperationException($"Unknown context type '{contextType}'.");

    public IReadOnlyList<ISyncHandler> All { get; }
    public IReadOnlyDictionary<Type, ISyncHandler> ByClrType { get; }

    public ISyncHandler? Find(string entityType) => _byType.GetValueOrDefault(entityType);

    public ISyncHandler Get(string entityType) =>
        Find(entityType) ?? throw new InvalidOperationException($"Unknown entity type '{entityType}'.");

    public IEnumerable<string> EntityTypes => All.Select(h => h.EntityType);
}
