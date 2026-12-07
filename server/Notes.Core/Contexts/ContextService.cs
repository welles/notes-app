using System.Collections.Concurrent;
using System.Text.Json.Nodes;
using Microsoft.EntityFrameworkCore;
using Notes.Core.Capture;
using Notes.Core.Data;
using Notes.Core.Sync;

namespace Notes.Core.Contexts;

/// <summary>
/// Managing the contexts of one context type from the web UI (<c>core.context</c> or a module's own one).
/// Uses the generic push, so rules are identical for clients. Get one via <see cref="ContextServices.For"/>;
/// the service for <c>core.context</c> is also registered directly.
/// </summary>
public sealed class ContextService(
    IDbContextFactory<NotesDbContext> dbFactory,
    SyncService sync,
    EntityActions actions,
    IContextSyncHandler handler,
    TimeProvider time)
{
    /// <summary>Entity type name of the contexts managed here (e.g. <c>core.context</c>).</summary>
    public string ContextType => handler.EntityType;

    /// <summary>The default context of this type (cannot be deleted).</summary>
    public Guid DefaultId => handler.DefaultId;

    public async Task<IReadOnlyList<ContextEntity>> ListAsync(CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        return await handler.ListContextsAsync(db, ct);
    }

    public async Task<ContextEntity?> GetAsync(Guid id, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        return await handler.GetContextAsync(db, id, includeDeleted: false, ct);
    }

    /// <summary>Order in which new contexts get their accent colour (grey is never assigned automatically).</summary>
    public static readonly IReadOnlyList<string> AccentOrder = ["blue", "green", "orange", "purple", "pink", "yellow"];

    /// <summary>The accent colour used least by <paramref name="taken"/>, earliest in <see cref="AccentOrder"/> on ties.</summary>
    public static string NextColor(IEnumerable<string?> taken)
    {
        var counts = taken.Where(c => c is not null).GroupBy(c => c!).ToDictionary(g => g.Key, g => g.Count());
        return AccentOrder.MinBy(c => counts.GetValueOrDefault(c))!;
    }

    /// <summary>A new context gets the next free accent colour unless one is given.</summary>
    public async Task<Guid> CreateAsync(string name, string? color = null, CancellationToken ct = default)
    {
        var live = await ListAsync(ct);
        var position = (live.Count == 0 ? 0 : live.Max(c => c.Position)) + 1;
        color ??= NextColor(live.Select(c => c.Color));

        var id = Guid.CreateVersion7();
        var now = SyncTime.Now(time);
        await sync.PushAsync([new PushEnvelope(ContextType, id, null, now, false, new JsonObject
        {
            ["name"] = name.Trim(),
            ["color"] = color,
            ["position"] = position,
            ["createdAt"] = SyncTime.Format(now),
        })], PushOrigin.Local, atomic: true, ct);
        return id;
    }

    public async Task UpdateAsync(Guid id, string? name = null, string? color = null, bool clearColor = false, double? position = null, CancellationToken ct = default)
    {
        var current = await GetAsync(id, ct) ?? throw new InvalidOperationException("Context does not exist.");
        var data = new JsonObject();
        if (name is not null) data["name"] = name.Trim();
        if (color is not null || clearColor) data["color"] = color;
        if (position is not null) data["position"] = position;
        await sync.PushAsync([new PushEnvelope(ContextType, id, current.Version, SyncTime.Now(time), false, data)], PushOrigin.Local, atomic: true, ct);
    }

    /// <summary>
    /// Gives every context without a colour (older data, "Privat") the next free accent colour, so the active context
    /// is always recognisable. A normal synced change; runs at startup.
    /// </summary>
    public async Task AssignMissingColorsAsync(CancellationToken ct = default)
    {
        var contexts = (await ListAsync(ct)).ToList();
        var taken = contexts.Select(c => c.Color).ToList();
        foreach (var c in contexts.Where(c => c.Color is null))
        {
            var color = NextColor(taken);
            taken.Add(color);
            await UpdateAsync(c.Id, color: color, ct: ct);
        }
    }

    /// <summary>
    /// A default context seeded with version 0 (a module's own context type, see <see cref="ContextEntityConfiguration{T}"/>)
    /// has no entry in the change log yet: an empty synced change gives it a version, so clients pull it. Runs at startup.
    /// </summary>
    public async Task PublishSeededDefaultAsync(CancellationToken ct = default)
    {
        if (await GetAsync(DefaultId, ct) is not { Version: 0 }) return;
        await sync.PushAsync([new PushEnvelope(ContextType, DefaultId, 0, SyncTime.Now(time), false, [])], PushOrigin.Local, atomic: true, ct);
    }

    /// <summary>Brings back a deleted context (undo).</summary>
    public async Task RestoreAsync(Guid id, CancellationToken ct = default)
    {
        ContextEntity current;
        await using (var db = await dbFactory.CreateDbContextAsync(ct))
            current = await handler.GetContextAsync(db, id, includeDeleted: true, ct) ?? throw new InvalidOperationException("Context does not exist.");
        await sync.PushAsync([new PushEnvelope(ContextType, id, current.Version, SyncTime.Now(time), false, [])], PushOrigin.Local, atomic: true, ct);
    }

    /// <summary>Deletes a context. Only allowed when it is empty and not the default context.</summary>
    public async Task<bool> TryDeleteAsync(Guid id, CancellationToken ct = default)
    {
        var current = await GetAsync(id, ct);
        if (current is null) return false;
        var response = await sync.PushAsync([new PushEnvelope(ContextType, id, current.Version, SyncTime.Now(time), true, null)], PushOrigin.Local, ct: ct);
        return response.Results[0].Status == PushStatus.Accepted;
    }

    /// <summary>All non-deleted entities (of all modules using this context type) in a context.</summary>
    public Task<IReadOnlyList<EntityRef>> ListContentAsync(Guid id, CancellationToken ct = default) =>
        actions.ListInContextAsync(ContextType, id, ct);

    public async Task<bool> IsEmptyAsync(Guid id, CancellationToken ct = default) =>
        (await ListContentAsync(id, ct)).Count == 0;

    /// <summary>"Move everything to …": moves all entities of all modules from one context to another of the same type.</summary>
    public async Task MoveAllAsync(Guid from, Guid to, CancellationToken ct = default) =>
        await actions.MoveToContextAsync(await ListContentAsync(from, ct), to, ct);
}

/// <summary>The <see cref="ContextService"/> of every registered context type.</summary>
public sealed class ContextServices(
    IDbContextFactory<NotesDbContext> dbFactory,
    SyncService sync,
    EntityActions actions,
    SyncHandlerRegistry handlers,
    TimeProvider time)
{
    private readonly ConcurrentDictionary<string, ContextService> _byType = new(StringComparer.Ordinal);

    /// <summary>Entity type names of all context types, <c>core.context</c> first.</summary>
    public IReadOnlyList<string> Types { get; } = handlers.ContextHandlers.Select(h => h.EntityType)
        .OrderBy(t => t == Context.TypeName ? 0 : 1).ToList();

    public ContextService Core => For(Context.TypeName);

    public ContextService For(string contextType) =>
        _byType.GetOrAdd(contextType, t => new ContextService(dbFactory, sync, actions, handlers.GetContextType(t), time));

    /// <summary>Startup: publishes seeded defaults of module context types and optionally assigns missing colours.</summary>
    public async Task PrepareAsync(bool assignColors, CancellationToken ct = default)
    {
        foreach (var type in Types)
        {
            await For(type).PublishSeededDefaultAsync(ct);
            if (assignColors) await For(type).AssignMissingColorsAsync(ct);
        }
    }
}
