using System.Text.Json.Nodes;
using Notes.Core.Capture;
using Notes.Core.Data;

namespace Notes.Core.Sync;

/// <summary>
/// Per-entity-type plug-in for the generic sync. Modules implement it by deriving from <see cref="SyncHandler{T}"/>.
/// The sync protocol only ever talks to this interface, never to concrete modules.
/// </summary>
public interface ISyncHandler
{
    string EntityType { get; }
    Type ClrType { get; }

    /// <summary>Order in which entries of a push are applied. Core types (contexts) come first.</summary>
    int ApplyOrder { get; }

    /// <summary>
    /// A delete made on an old version: normally the edit made meanwhile wins and the entity stays. True = last write
    /// wins instead (the later of the delete and the stored change), for data where a lost edit is cheaper than a
    /// delete that keeps bouncing (a bought shopping item).
    /// </summary>
    bool StaleDeleteByLastWrite { get; }

    /// <summary>
    /// Context type (entity type name, e.g. <c>core.context</c>) the entities of this type belong to via <c>contextId</c>;
    /// null if they are not context-scoped. Pushes are validated against contexts of exactly this type.
    /// </summary>
    string? ContextType { get; }

    bool IsContextScoped => ContextType is not null;

    /// <summary>Documentation type describing <c>data</c> of this entity type in the OpenAPI spec (API contract only).</summary>
    Type? DataSchema { get; }

    Task<SyncEntity?> FindAsync(NotesDbContext db, Guid id, CancellationToken ct);
    Task<IReadOnlyList<SyncEntity>> LoadAsync(NotesDbContext db, IReadOnlyCollection<Guid> ids, CancellationToken ct);

    /// <summary>Non-deleted entities in the given context of <see cref="ContextType"/> (empty for types that are not context-scoped).</summary>
    Task<IReadOnlyList<SyncEntity>> ListInContextAsync(NotesDbContext db, Guid contextId, CancellationToken ct);

    SyncEntity Create(Guid id);
    JsonObject Serialize(SyncEntity entity);

    /// <summary>
    /// Validates <paramref name="data"/> completely and returns an action that merges it into an entity
    /// (missing fields unchanged, explicit null clears, unknown fields preserved). Throws <see cref="SyncDataException"/>
    /// before anything is mutated.
    /// </summary>
    Action<SyncEntity> PrepareApply(JsonObject data);

    /// <summary>
    /// Like <see cref="PrepareApply"/>, for a change that was not made on the stored version (a create of an id that
    /// already exists, or an old base version). A type can keep what the writer could not have known. Default: the same.
    /// </summary>
    Action<SyncEntity> PrepareStaleApply(JsonObject data) => PrepareApply(data);

    SyncEntity Clone(SyncEntity entity);

    /// <summary>Why the entity as it would be stored is invalid (e.g. a required field never sent), or null if it is fine.</summary>
    string? Invalid(SyncEntity entity);

    /// <summary>Whether the loser of a last-write-wins conflict differs enough from the winner to keep a copy.</summary>
    bool NeedsConflictCopy(SyncEntity winner, SyncEntity loser);

    /// <summary>New entity (new id, not yet added) holding the loser's content, marked as conflict copy.</summary>
    SyncEntity CreateConflictCopy(SyncEntity loser, Guid newId, DateTime now);

    /// <summary>Neutral content for "convert to …". Null if the type cannot be exported.</summary>
    CaptureContent? Export(SyncEntity entity);

    /// <summary>
    /// Called after a push entry was applied (not for rejected or replayed ones), before it is saved: <paramref name="entity"/>
    /// is what is stored now (tracked, changes are saved with it), <paramref name="lost"/> the change that lost an edit-vs-edit
    /// conflict to the stored state and is stored nowhere (null otherwise), <paramref name="author"/> who made it. For types that keep more than the current state
    /// (a history of versions). Default: nothing.
    /// </summary>
    Task AppliedAsync(NotesDbContext db, SyncEntity entity, SyncEntity? lost, SyncAuthor author, CancellationToken ct) => Task.CompletedTask;

    /// <summary>Hard-deletes tombstones older than <paramref name="cutoff"/>; returns the purged (id, version) pairs.</summary>
    Task<IReadOnlyList<(Guid Id, long Version)>> PurgeTombstonesAsync(NotesDbContext db, DateTime cutoff, CancellationToken ct);
}
