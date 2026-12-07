using Notes.Core.Sync;

namespace Notes.Core.Contexts;

/// <summary>
/// A context like "Arbeit" or "Privat", shared by the modules that do not keep their own context type (e.g. Stickies).
/// Core entity type <c>core.context</c>.
/// </summary>
[SyncEntityType(TypeName)]
public sealed class Context : ContextEntity
{
    public const string TypeName = "core.context";

    /// <summary>Fixed, well-known id of the default context "Privat". Clients know it too, so offline first starts never create duplicates.</summary>
    public static readonly Guid DefaultId = Guid.Parse("019a0000-0000-7000-8000-000000000001");
}

/// <summary>Seeded with version 1 and its <c>sync_changes</c> row in the first migration (see <c>NotesDbContext</c>).</summary>
internal sealed class ContextConfiguration() : ContextEntityConfiguration<Context>("core_context", Context.DefaultId, seedVersion: 1);

public sealed class ContextSyncHandler() : ContextSyncHandler<Context>(Context.DefaultId)
{
    public override Type DataSchema => typeof(ContextData);
}

/// <summary><c>data</c> of <c>core.context</c> (API documentation).</summary>
[System.ComponentModel.Description("data of entity type core.context")]
public sealed record ContextData(
    Guid Id, DateTime CreatedAt, DateTime ModifiedAt, DateTime? DeletedAt, long Version,
    string Name,
    [property: System.ComponentModel.Description("Optional accent colour. Unknown values must be preserved.")] string? Color,
    double Position) : SyncDataBase(Id, CreatedAt, ModifiedAt, DeletedAt, Version);
