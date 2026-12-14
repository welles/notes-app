using System.Text.Json.Nodes;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.Logging;
using Notes.Core.Ai;
using Notes.Core.Data;
using Notes.Core.Sync;

namespace Notes.Modules.Ideas;

/// <summary>
/// Draws an icon for every living idea that has none (see <see cref="IconPainter"/>), from its title or else the first
/// line of its text. Only once the idea has rested a moment (<see cref="Settle"/>): a title being typed in the editor is
/// saved every few hundred milliseconds and would be drawn half-written. Own daily cap <c>Notes:Ai:IdeaIconsPerDay</c>.
/// </summary>
public sealed class IdeaIconPainter(
    IDbContextFactory<NotesDbContext> dbFactory,
    SyncService sync,
    IStructuredAi ai,
    TimeProvider time,
    ILogger<IdeaIconPainter> log,
    IConfiguration? config = null) : IconPainter(ai, time, log, config, "Notes:Ai:IdeaIconsPerDay")
{
    public static readonly TimeSpan Settle = TimeSpan.FromMinutes(1);

    internal static readonly string Instructions = BuildPrompt(
        "Du zeichnest Icons für die Einträge einer Ideensammlung, als SVG. Du bekommst den Titel einer Idee (oder ihre erste Zeile).",
        """
        - Ein Symbol für den Gegenstand der Idee, das man beim Überfliegen der Liste sofort wiedererkennt: »Kräuterbeet
          auf dem Balkon« → Topfpflanze, »App für Einkaufslisten« → Einkaufswagen, »Podcast über Stadtgeschichte« →
          Mikrofon. Bei abstrakten Ideen ein konkretes Bild für den Kern, kein allgemeines Ideen-Symbol: keine Glühbirne,
          kein Gehirn, kein Fragezeichen, keine Person.
        """);

    private static readonly HashSet<string> Types = [Idea.TypeName];

    public override IReadOnlySet<string> WatchedTypes => Types;

    protected override string Prompt => Instructions;

    protected override async Task<IReadOnlyList<Candidate>> CandidatesAsync(CancellationToken ct)
    {
        var rested = SyncTime.Now(Time) - Settle;
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        return (await db.Set<Idea>().AsNoTracking()
                .Where(i => i.DeletedAt == null && i.TouchedAt <= rested && (i.Icon == null || !i.Icon.Contains(IconSvg.StyleMark)))
                .OrderBy(i => i.CreatedAt).ThenBy(i => i.Id)
                .ToListAsync(ct))
            // A title or a cleaned-up text on its way would change what is drawn.
            .Where(i => !i.IsArchived && i.DisplayTitle.Length > 0 && !IdeaCaptureReader.WaitsForAi(i))
            .Select(i => new Candidate(i.Id, i.DisplayTitle, i.Icon != null, i.Version))
            .ToList();
    }

    public override async Task<DateTime?> NextRestedAsync(CancellationToken ct)
    {
        // A few seconds of overlap with the pass just done: an idea that came to rest in between must not fall through.
        var rested = SyncTime.Now(Time) - Settle - TimeSpan.FromSeconds(5);
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var touched = await db.Set<Idea>().AsNoTracking()
            .Where(i => i.DeletedAt == null && i.TouchedAt > rested && (i.Icon == null || !i.Icon.Contains(IconSvg.StyleMark)))
            .OrderBy(i => i.TouchedAt)
            .Select(i => (DateTime?)i.TouchedAt)
            .FirstOrDefaultAsync(ct);
        return touched + Settle;
    }

    protected override async Task<long?> StillMissingAsync(Guid id, CancellationToken ct)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var idea = await db.Set<Idea>().AsNoTracking().FirstOrDefaultAsync(i => i.Id == id && i.DeletedAt == null, ct);
        return idea is null || idea.IsArchived || IconSvg.IsCurrent(idea.Icon) ? null : idea.Version;
    }

    /// <summary>Only on the idea as drawn: renamed meanwhile, the icon shows the old name and is dropped (drawn anew).</summary>
    protected override async Task<bool> StoreAsync(Guid id, string name, string icon, CancellationToken ct)
    {
        var response = await sync.PushCurrentAsync(async token =>
        {
            await using var db = await dbFactory.CreateDbContextAsync(token);
            var stored = await db.Set<Idea>().AsNoTracking().FirstOrDefaultAsync(i => i.Id == id, token);
            if (stored is not { DeletedAt: null } || stored.IsArchived || stored.DisplayTitle != name || IconSvg.IsCurrent(stored.Icon)) return [];
            // The idea's own time: a real edit made after it (even offline) still wins.
            return [new PushEnvelope(Idea.TypeName, id, stored.Version, stored.ModifiedAt, false, new JsonObject { ["icon"] = icon })];
        }, ct);
        return response.Results.Any(r => r.Status == PushStatus.Accepted);
    }
}
