using System.Text.Json.Nodes;
using Microsoft.EntityFrameworkCore;
using Notes.Core.Data;
using Notes.Core.Sync;

namespace Notes.Modules.Tasks;

/// <summary>Places for reminders (<see cref="TaskPlace"/>) for the web UI; every write is a push on the stored version.</summary>
public sealed class TaskPlacesService(IDbContextFactory<NotesDbContext> dbFactory, SyncService sync, TimeProvider time)
{
    /// <summary>Places that are not deleted, in their order.</summary>
    public async Task<IReadOnlyList<TaskPlace>> ListAsync(CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        return await db.Set<TaskPlace>().AsNoTracking().Where(p => p.DeletedAt == null).OrderBy(p => p.Position).ThenBy(p => p.CreatedAt).ToListAsync(ct);
    }

    /// <summary>Names of all places by id, deleted ones left out (their reminders rest).</summary>
    public async Task<IReadOnlyDictionary<Guid, string>> NamesAsync(CancellationToken ct = default) =>
        (await ListAsync(ct)).ToDictionary(p => p.Id, p => p.Name);

    /// <summary>A new place at the end, not set yet (no coordinates).</summary>
    public async Task<Guid> CreateAsync(string name, CancellationToken ct = default)
    {
        var clean = name.Trim();
        if (clean.Length == 0) throw new ArgumentException("Name is empty.", nameof(name));
        if (clean.Length > TaskPlace.MaxNameLength) clean = clean[..TaskPlace.MaxNameLength];
        var places = await ListAsync(ct);
        var id = Guid.CreateVersion7();
        var now = SyncTime.Now(time);
        await sync.PushAsync([new PushEnvelope(TaskPlace.TypeName, id, null, now, false, new JsonObject
        {
            ["createdAt"] = JsonFields.Value(now),
            ["name"] = clean,
            ["latitude"] = null,
            ["longitude"] = null,
            ["radius"] = null,
            ["address"] = null,
            ["position"] = places.Count == 0 ? 0 : places.Max(p => p.Position) + 1,
        })], PushOrigin.Local, atomic: true, ct);
        return id;
    }

    public Task RenameAsync(Guid id, string name, CancellationToken ct = default) =>
        name.Trim() is { Length: > 0 } clean ? PushAsync(id, new JsonObject { ["name"] = clean.Length > TaskPlace.MaxNameLength ? clean[..TaskPlace.MaxNameLength] : clean }, ct) : Task.CompletedTask;

    /// <summary>Radius in metres, clamped to what is allowed; null = the default.</summary>
    public Task SetRadiusAsync(Guid id, int? radius, CancellationToken ct = default) =>
        PushAsync(id, new JsonObject { ["radius"] = radius is { } r ? Math.Clamp(r, TaskPlace.MinRadius, TaskPlace.MaxRadius) : null }, ct);

    public Task SetAddressAsync(Guid id, string? address, CancellationToken ct = default)
    {
        var clean = address?.Trim() is { Length: > 0 } a ? (a.Length > TaskPlace.MaxAddressLength ? a[..TaskPlace.MaxAddressLength] : a) : null;
        return PushAsync(id, new JsonObject { ["address"] = clean }, ct);
    }

    /// <summary>Sets the coordinates (rounded to about 1 m), or removes them (null): then the place is not set.</summary>
    /// <returns>False when the place is gone (deleted, also on another device).</returns>
    public Task<bool> SetLocationAsync(Guid id, (double Latitude, double Longitude)? location, CancellationToken ct = default) =>
        PushAsync(id, new JsonObject
        {
            ["latitude"] = location is { } l ? Math.Round(Math.Clamp(l.Latitude, -90, 90), 6) : null,
            ["longitude"] = location is { } m ? Math.Round(Math.Clamp(m.Longitude, -180, 180), 6) : null,
        }, ct);

    /// <summary>The places in this order (ids not in the list keep theirs).</summary>
    public async Task ReorderAsync(IReadOnlyList<Guid> order, CancellationToken ct = default)
    {
        var places = (await ListAsync(ct)).ToDictionary(p => p.Id);
        var now = SyncTime.Now(time);
        var entries = order.Select((id, i) => (id, i)).Where(x => places.TryGetValue(x.id, out var p) && p.Position != x.i)
            .Select(x => new PushEnvelope(TaskPlace.TypeName, x.id, places[x.id].Version, now, false, new JsonObject { ["position"] = x.i }))
            .ToList();
        if (entries.Count > 0) await sync.PushAsync(entries, PushOrigin.Local, ct: ct);
    }

    /// <summary>Tombstone; reminders on it rest until it is restored.</summary>
    public Task DeleteAsync(Guid id, CancellationToken ct = default) => SetDeletedAsync(id, true, ct);

    public Task RestoreAsync(Guid id, CancellationToken ct = default) => SetDeletedAsync(id, false, ct);

    private async Task SetDeletedAsync(Guid id, bool deleted, CancellationToken ct)
    {
        if (await GetAsync(id, ct) is not { } place || place.IsDeleted == deleted) return;
        await sync.PushAsync([new PushEnvelope(TaskPlace.TypeName, id, place.Version, SyncTime.Now(time), deleted, deleted ? null : [])], PushOrigin.Local, ct: ct);
    }

    private async Task<TaskPlace?> GetAsync(Guid id, CancellationToken ct)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        return await db.Set<TaskPlace>().AsNoTracking().FirstOrDefaultAsync(p => p.Id == id, ct);
    }

    /// <summary>A change on the stored version; false when the place is gone or the change was not taken.</summary>
    private async Task<bool> PushAsync(Guid id, JsonObject data, CancellationToken ct)
    {
        if (await GetAsync(id, ct) is not { DeletedAt: null } place) return false;
        var result = await sync.PushAsync([new PushEnvelope(TaskPlace.TypeName, id, place.Version, SyncTime.Now(time), false, data)], PushOrigin.Local, ct: ct);
        return result.Results[0].Status == PushStatus.Accepted;
    }
}
