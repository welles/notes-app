using System.Text.Json.Nodes;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Metadata.Builders;
using Notes.Core.Data;
using Notes.Core.Sync;

namespace Notes.Core.Contexts;

/// <summary>
/// Base of every context type: the shared <c>core.context</c> (<see cref="Context"/>) and contexts a module keeps for
/// itself (e.g. <c>tasks.context</c>). Entities of a module are scoped to exactly one context type
/// (<see cref="ISyncHandler.ContextType"/>).
/// </summary>
public abstract class ContextEntity : SyncEntity
{
    public string Name { get; set; } = "";

    /// <summary>Optional accent colour. Stored as string so values from newer versions survive.</summary>
    public string? Color { get; set; }

    public double Position { get; set; }
}

/// <summary>Sync handler of a context type: knows its fixed default context and lists its contexts for the core.</summary>
public interface IContextSyncHandler : ISyncHandler
{
    /// <summary>Fixed, well-known id of this type's default context. It can never be deleted.</summary>
    Guid DefaultId { get; }

    /// <summary>Non-deleted contexts of this type in display order (not tracked).</summary>
    Task<IReadOnlyList<ContextEntity>> ListContextsAsync(NotesDbContext db, CancellationToken ct);

    /// <summary>One context of this type (not tracked), deleted ones only with <paramref name="includeDeleted"/>.</summary>
    Task<ContextEntity?> GetContextAsync(NotesDbContext db, Guid id, bool includeDeleted, CancellationToken ct);

    /// <summary>All contexts of this type, deleted ones included (not tracked).</summary>
    IQueryable<ContextEntity> QueryAll(NotesDbContext db);
}

/// <summary>
/// Sync handler of a context type. A module declares its own context type with an entity deriving from
/// <see cref="ContextEntity"/> and <c>sealed class XContextSyncHandler() : ContextSyncHandler&lt;XContext&gt;(XContext.DefaultId);</c>.
/// Context types are applied before all other types in a push (and deleted after them).
/// </summary>
public abstract class ContextSyncHandler<T>(Guid defaultId) : SyncHandler<T>, IContextSyncHandler where T : ContextEntity, new()
{
    public Guid DefaultId { get; } = defaultId;

    public override int ApplyOrder => 0;

    protected override IReadOnlyCollection<string> Fields { get; } = ["name", "color", "position"];

    protected override void Write(T e, JsonObject data)
    {
        data["name"] = e.Name;
        data["color"] = e.Color;
        data["position"] = e.Position;
    }

    protected override Action<T> Parse(JsonObject data)
    {
        var hasName = JsonFields.Has(data, "name", out var n);
        var name = hasName ? JsonFields.String(n, "name") ?? "" : null;
        var hasColor = JsonFields.Has(data, "color", out var c);
        var color = hasColor ? JsonFields.String(c, "color") : null;
        var hasPos = JsonFields.Has(data, "position", out var p);
        var pos = hasPos && p is not null ? JsonFields.Double(p, "position") : 0;
        return e =>
        {
            if (hasName) e.Name = name!;
            if (hasColor) e.Color = color;
            if (hasPos) e.Position = pos;
        };
    }

    public async Task<IReadOnlyList<ContextEntity>> ListContextsAsync(NotesDbContext db, CancellationToken ct) =>
        await db.Set<T>().AsNoTracking().Where(c => c.DeletedAt == null)
            .OrderBy(c => c.Position).ThenBy(c => c.Name).ToListAsync(ct);

    public async Task<ContextEntity?> GetContextAsync(NotesDbContext db, Guid id, bool includeDeleted, CancellationToken ct) =>
        await db.Set<T>().AsNoTracking().FirstOrDefaultAsync(c => c.Id == id && (includeDeleted || c.DeletedAt == null), ct);

    public IQueryable<ContextEntity> QueryAll(NotesDbContext db) => db.Set<T>().AsNoTracking();
}

/// <summary>
/// Table and seeded default context of a context type. The default of a module's own context type is seeded with
/// version 0; <see cref="ContextService.PublishSeededDefaultAsync"/> (run at startup) gives it a real version so clients pull it.
/// </summary>
public class ContextEntityConfiguration<T>(string table, Guid defaultId, string defaultName = "Privat", long seedVersion = 0)
    : IEntityTypeConfiguration<T> where T : ContextEntity, new()
{
    public virtual void Configure(EntityTypeBuilder<T> e)
    {
        e.ToTable(table);
        var seeded = new DateTime(2026, 1, 1, 0, 0, 0, DateTimeKind.Utc);
        e.HasData(new T
        {
            Id = defaultId,
            Name = defaultName,
            Position = 0,
            CreatedAt = seeded,
            ModifiedAt = seeded,
            Version = seedVersion,
        });
    }
}
