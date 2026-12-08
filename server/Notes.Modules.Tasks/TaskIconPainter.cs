using System.Text.Json.Nodes;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.Logging;
using Notes.Core.Ai;
using Notes.Core.Data;
using Notes.Core.Sync;

namespace Notes.Modules.Tasks;

/// <summary>
/// Draws an icon for every open task that has none (see <see cref="IconPainter"/>) from its title; completed tasks are
/// not drawn. Own daily cap <c>Notes:Ai:TaskIconsPerDay</c>, next to the shopping icons'.
/// </summary>
public sealed class TaskIconPainter(
    IDbContextFactory<NotesDbContext> dbFactory,
    SyncService sync,
    IStructuredAi ai,
    TimeProvider time,
    ILogger<TaskIconPainter> log,
    IConfiguration? config = null) : IconPainter(ai, time, log, config, "Notes:Ai:TaskIconsPerDay")
{
    internal static readonly string Instructions = BuildPrompt(
        "Du zeichnest Icons für die Einträge einer Aufgabenliste, als SVG. Du bekommst den Titel einer Aufgabe.",
        """
        - Ein Symbol für die Tätigkeit oder den Gegenstand der Aufgabe, das jeder sofort damit verbindet: »Zahnarzt
          anrufen« → Zahn oder Telefon, »Steuererklärung abgeben« → Formular, »Rasen mähen« → Rasenmäher. Kein Häkchen,
          keine Checkbox, keine Liste, keine Person.
        """);

    private static readonly HashSet<string> Types = [TaskItem.TypeName];

    public override IReadOnlySet<string> WatchedTypes => Types;

    protected override string Prompt => Instructions;

    /// <summary>
    /// Open tasks without an icon in today's style, oldest first (<c>Redraw</c>: one in an older style). Not while the
    /// AI may still correct the title (<see cref="TaskItem.InputPending"/>).
    /// </summary>
    protected override async Task<IReadOnlyList<Candidate>> CandidatesAsync(CancellationToken ct)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        return (await db.Set<TaskItem>().AsNoTracking()
                .Where(t => t.DeletedAt == null && t.CompletedAt == null && !t.InputPending && (t.Icon == null || !t.Icon.Contains(IconSvg.StyleMark)))
                .OrderBy(t => t.CreatedAt).ThenBy(t => t.Id)
                .Select(t => new { t.Id, t.Title, t.Version, HasIcon = t.Icon != null })
                .ToListAsync(ct))
            .Select(t => new Candidate(t.Id, t.Title, t.HasIcon, t.Version))
            .ToList();
    }

    protected override async Task<long?> StillMissingAsync(Guid id, CancellationToken ct)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var task = await db.Set<TaskItem>().AsNoTracking().Where(t => t.Id == id && t.DeletedAt == null && t.CompletedAt == null)
            .Select(t => new { t.Version, t.Icon }).FirstOrDefaultAsync(ct);
        return task is null || IconSvg.IsCurrent(task.Icon) ? null : task.Version;
    }

    /// <summary>Only on the task as drawn: renamed meanwhile, the icon shows the old title and is dropped (drawn anew).</summary>
    protected override async Task<bool> StoreAsync(Guid id, string name, string icon, CancellationToken ct)
    {
        var response = await sync.PushCurrentAsync(async token =>
        {
            await using var db = await dbFactory.CreateDbContextAsync(token);
            var stored = await db.Set<TaskItem>().AsNoTracking().FirstOrDefaultAsync(t => t.Id == id, token);
            if (stored is not { DeletedAt: null, CompletedAt: null } || stored.Title != name || IconSvg.IsCurrent(stored.Icon)) return [];
            // The task's own time: a real edit made after it (even offline) still wins.
            return [new PushEnvelope(TaskItem.TypeName, id, stored.Version, stored.ModifiedAt, false, new JsonObject { ["icon"] = icon })];
        }, ct);
        return response.Results.Any(r => r.Status == PushStatus.Accepted);
    }
}
