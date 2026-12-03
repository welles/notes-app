using System.Text.Json.Nodes;
using Microsoft.EntityFrameworkCore;
using Notes.Core.Capture;
using Notes.Core.Data;
using Notes.Core.Sync;

namespace Notes.Core.Contexts;

/// <summary>Managing contexts from the web UI. Uses the generic push, so rules are identical for clients.</summary>
public sealed class ContextService(
    IDbContextFactory<NotesDbContext> dbFactory,
    SyncService sync,
    EntityActions actions,
    TimeProvider time)
{
    public async Task<IReadOnlyList<Context>> ListAsync(CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        return await db.Contexts.AsNoTracking().Where(c => c.DeletedAt == null)
            .OrderBy(c => c.Position).ThenBy(c => c.Name).ToListAsync(ct);
    }

    public async Task<Context?> GetAsync(Guid id, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        return await db.Contexts.AsNoTracking().FirstOrDefaultAsync(c => c.Id == id && c.DeletedAt == null, ct);
    }

    /// <summary>Order in which new contexts get their accent colour (grey only once all others are taken twice over).</summary>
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
        double position;
        await using (var db = await dbFactory.CreateDbContextAsync(ct))
        {
            var live = await db.Contexts.Where(c => c.DeletedAt == null).Select(c => new { c.Position, c.Color }).ToListAsync(ct);
            position = (live.Count == 0 ? 0 : live.Max(c => c.Position)) + 1;
            color ??= NextColor(live.Select(c => c.Color));
        }

        var id = Guid.CreateVersion7();
        var now = SyncTime.Now(time);
        await sync.PushAsync([new PushEnvelope(Context.TypeName, id, null, now, false, new JsonObject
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
        await sync.PushAsync([new PushEnvelope(Context.TypeName, id, current.Version, SyncTime.Now(time), false, data)], PushOrigin.Local, atomic: true, ct);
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

    /// <summary>Brings back a deleted context (undo).</summary>
    public async Task RestoreAsync(Guid id, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var current = await db.Contexts.AsNoTracking().FirstOrDefaultAsync(c => c.Id == id, ct) ?? throw new InvalidOperationException("Context does not exist.");
        await sync.PushAsync([new PushEnvelope(Context.TypeName, id, current.Version, SyncTime.Now(time), false, [])], PushOrigin.Local, atomic: true, ct);
    }

    /// <summary>Deletes a context. Only allowed when it is empty and not the default context.</summary>
    public async Task<bool> TryDeleteAsync(Guid id, CancellationToken ct = default)
    {
        var current = await GetAsync(id, ct);
        if (current is null) return false;
        var response = await sync.PushAsync([new PushEnvelope(Context.TypeName, id, current.Version, SyncTime.Now(time), true, null)], PushOrigin.Local, ct: ct);
        return response.Results[0].Status == PushStatus.Accepted;
    }

    public async Task<bool> IsEmptyAsync(Guid id, CancellationToken ct = default) =>
        (await actions.ListInContextAsync(id, ct)).Count == 0;

    /// <summary>"Move everything to …": moves all entities of all modules from one context to another.</summary>
    public async Task MoveAllAsync(Guid from, Guid to, CancellationToken ct = default) =>
        await actions.MoveToContextAsync(await actions.ListInContextAsync(from, ct), to, ct);
}
