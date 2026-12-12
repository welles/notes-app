using System.Linq.Expressions;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Notes.Core.Contexts;
using Notes.Core.Data;
using Notes.Core.Modules;
using Notes.Core.Sync;

namespace Notes.Core.Trash;

/// <summary>
/// One deleted entity as the trash shows it. <c>Kind</c> names the type ("Sticky", "Laden"), <c>Context</c> the name of
/// its context (null for types without one), <c>Icon</c> a sanitised SVG if the type has one.
/// </summary>
public sealed record TrashEntry(EntityRef Ref, string Kind, string Title, string? Detail, string? Context, string? Icon, DateTime DeletedAt);

/// <summary>
/// An entity type that shows in a module's trash. Registered by the module with <see cref="TrashExtensions.AddTrash{T}"/>;
/// the module's context type is added by the core (deleted contexts show in the trash of each module using them).
/// </summary>
public interface ITrashSource
{
    string ModuleKey { get; }
    string EntityType { get; }

    /// <summary>Deleted entities of this type deleted at or after <paramref name="since"/>, not tracked.</summary>
    Task<IReadOnlyList<(SyncEntity Entity, TrashEntry Entry)>> ListAsync(NotesDbContext db, DateTime since, CancellationToken ct);
}

/// <summary>
/// Describes how a deleted entity of type <typeparamref name="T"/> appears in the trash. <c>Include</c> leaves out
/// deletions that are not a user's "delete" (a bought shopping item, an empty sticky): it is evaluated in the database.
/// </summary>
public sealed class TrashSource<T>(
    string moduleKey, string kind, Func<T, string> title,
    Expression<Func<T, bool>>? include = null, Func<T, string?>? detail = null, Func<T, string?>? icon = null) : ITrashSource
    where T : SyncEntity
{
    public string ModuleKey => moduleKey;
    public string EntityType { get; } = SyncEntityTypeAttribute.Of(typeof(T));

    public async Task<IReadOnlyList<(SyncEntity Entity, TrashEntry Entry)>> ListAsync(NotesDbContext db, DateTime since, CancellationToken ct)
    {
        var query = db.Set<T>().AsNoTracking().Where(e => e.DeletedAt != null && e.DeletedAt >= since);
        if (include is not null) query = query.Where(include);
        return (await query.ToListAsync(ct))
            .Select(e => ((SyncEntity)e, new TrashEntry(new EntityRef(EntityType, e.Id), kind, title(e), detail?.Invoke(e), null, icon?.Invoke(e), e.DeletedAt!.Value)))
            .ToList();
    }
}

public static class TrashExtensions
{
    /// <summary>Shows deleted entities of <typeparamref name="T"/> in the trash of module <paramref name="moduleKey"/>.</summary>
    public static IServiceCollection AddTrash<T>(
        this IServiceCollection services, string moduleKey, string kind, Func<T, string> title,
        Expression<Func<T, bool>>? include = null, Func<T, string?>? detail = null, Func<T, string?>? icon = null)
        where T : SyncEntity =>
        services.AddSingleton<ITrashSource>(new TrashSource<T>(moduleKey, kind, title, include, detail, icon));

    /// <summary>A short one-line title from free text: first non-empty line, Markdown heading/list marks removed, at most 80 characters.</summary>
    public static string FirstLine(string? text)
    {
        var line = (text ?? "").Split('\n').Select(l => l.Trim()).FirstOrDefault(l => l.Length > 0) ?? "";
        line = line.TrimStart('#', '-', '*', '>', ' ').Trim();
        if (line.StartsWith("[ ] ", StringComparison.Ordinal) || line.StartsWith("[x] ", StringComparison.OrdinalIgnoreCase)) line = line[4..];
        return line.Length <= 80 ? line : line[..79].TrimEnd() + "…";
    }
}

/// <summary>
/// The trash of each module: what was deleted in the last <see cref="Retention"/> (tombstones keep the full entity, so
/// nothing extra is stored), and bringing it back. Restoring is an ordinary change on the current version, so it syncs to
/// every device like any edit and also restores a deleted context of the entity.
/// </summary>
public sealed class TrashService(
    IDbContextFactory<NotesDbContext> dbFactory, IEnumerable<ITrashSource> sources, ModuleSet modules, SyncHandlerRegistry handlers,
    SyncService sync, TimeProvider time)
{
    /// <summary>How long deleted things stay in the trash. Tombstones live longer (for sync), but are not shown any more.</summary>
    public static readonly TimeSpan Retention = TimeSpan.FromDays(30);

    private readonly IReadOnlyList<ITrashSource> _sources = sources.ToList();

    /// <summary>Whether the module has a trash (sources of its own or a context type).</summary>
    public bool Has(IModule module) => module.ContextType is not null || _sources.Any(s => s.ModuleKey == module.Key);

    /// <summary>Entity types whose changes can change the module's trash.</summary>
    public IReadOnlySet<string> EntityTypes(string moduleKey) =>
        _sources.Where(s => s.ModuleKey == moduleKey).Select(s => s.EntityType)
            .Concat(modules.Modules.FirstOrDefault(m => m.Key == moduleKey)?.ContextType is { } type ? [type] : [])
            .ToHashSet();

    /// <summary>Whole days an entry deleted at <paramref name="deletedAt"/> still stays in the trash (at least 1 while shown).</summary>
    public int DaysLeft(DateTime deletedAt) =>
        Math.Clamp((int)Math.Ceiling((deletedAt + Retention - SyncTime.Now(time)).TotalDays), 1, (int)Retention.TotalDays);

    /// <summary>The trash of a module, most recently deleted first.</summary>
    public async Task<IReadOnlyList<TrashEntry>> ListAsync(string moduleKey, CancellationToken ct = default)
    {
        var module = modules.Modules.FirstOrDefault(m => m.Key == moduleKey);
        if (module is null) return [];
        var since = SyncTime.Now(time) - Retention;
        await using var db = await dbFactory.CreateDbContextAsync(ct);

        var found = new List<(SyncEntity Entity, TrashEntry Entry)>();
        if (module.ContextType is { } contextType)
        {
            var contexts = await handlers.GetContextType(contextType).QueryAll(db)
                .Where(c => c.DeletedAt != null && c.DeletedAt >= since).ToListAsync(ct);
            found.AddRange(contexts.Select(c => ((SyncEntity)c,
                new TrashEntry(new EntityRef(contextType, c.Id), "Kontext", c.Name, null, null, null, c.DeletedAt!.Value))));
        }
        foreach (var source in _sources.Where(s => s.ModuleKey == moduleKey))
            found.AddRange(await source.ListAsync(db, since, ct));

        // Context names (also of deleted contexts: restoring brings the context back with it).
        var names = new Dictionary<Guid, string>();
        if (module.ContextType is { } type)
            foreach (var c in await handlers.GetContextType(type).QueryAll(db).ToListAsync(ct))
                names[c.Id] = c.Name;

        return found
            .Select(f => f.Entity is ContextScopedEntity scoped ? f.Entry with { Context = names.GetValueOrDefault(scoped.ContextId) } : f.Entry)
            .OrderByDescending(e => e.DeletedAt).ThenBy(e => e.Title, StringComparer.CurrentCultureIgnoreCase)
            .ToList();
    }

    /// <summary>Brings a deleted entity back (with its context, if that was deleted too). False if it is not deleted (any more).</summary>
    public async Task<bool> RestoreAsync(EntityRef reference, CancellationToken ct = default)
    {
        if (handlers.Find(reference.EntityType) is not { } handler) return false;
        var response = await sync.PushCurrentAsync(async c =>
        {
            await using var db = await dbFactory.CreateDbContextAsync(c);
            var entity = await handler.FindAsync(db, reference.Id, c);
            return entity is { DeletedAt: not null }
                ? [new PushEnvelope(reference.EntityType, reference.Id, entity.Version, SyncTime.Now(time), false, [])]
                : [];
        }, ct);
        return response.Results is [{ Status: PushStatus.Accepted }];
    }
}
