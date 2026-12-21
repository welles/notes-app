using System.Text.Json.Nodes;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.Logging;
using Notes.Core.Ai;
using Notes.Core.Data;
using Notes.Core.Sync;

namespace Notes.Modules.Checklists;

/// <summary>
/// Draws the icons of the checklists (see <see cref="IconPainter"/>), in this order: templates (from the title; their runs
/// without an icon get it too), runs without a living template (from their title), then the texts of sections and points
/// (<see cref="ChecklistIcon"/>, one per text, shared everywhere). Only what belongs to a living template or run. One
/// daily cap for all of it: <c>Notes:Ai:ChecklistIconsPerDay</c>.
/// </summary>
public sealed class ChecklistIconPainter(
    IDbContextFactory<NotesDbContext> dbFactory,
    SyncService sync,
    IStructuredAi ai,
    TimeProvider time,
    ILogger<ChecklistIconPainter> log,
    IConfiguration? config = null) : IconPainter(ai, time, log, config, "Notes:Ai:ChecklistIconsPerDay")
{
    internal static readonly string Instructions = BuildPrompt(
        "Du zeichnest Icons für Checklisten (Packlisten, Abläufe), als SVG. Du bekommst den Namen einer Checkliste, eines Abschnitts oder eines Punkts darin.",
        """
        - Ein Symbol für den Gegenstand oder die Tätigkeit, das jeder sofort damit verbindet: »Zahnbürste« → Zahnbürste,
          »Pass« → Reisepass, »Fenster schließen« → Fenster, »Bad« → Badewanne, »Packliste Strand« → Koffer oder
          Sonnenschirm, »Wochenreview« → Kalenderblatt. Kein Häkchen, keine Checkbox, keine Liste, keine Person.
        """);

    private static readonly HashSet<string> Types =
        [ChecklistTemplate.TypeName, ChecklistRun.TypeName, ChecklistSection.TypeName, ChecklistItem.TypeName, ChecklistIcon.TypeName];

    public override IReadOnlySet<string> WatchedTypes => Types;

    protected override string Prompt => Instructions;

    private enum Kind { Template, Run, Text }

    /// <summary>A subject as far as the painter needs it: whether it has an icon and whether that is in today's style (no SVG loaded).</summary>
    private sealed record Subject(Kind Kind, Guid Id, string Name, bool HasIcon, bool Current, long Version);

    /// <summary>Everything that should have an icon now, in drawing order (several texts with one icon id count once).</summary>
    private async Task<List<Subject>> SubjectsAsync(NotesDbContext db, CancellationToken ct)
    {
        var mark = IconSvg.StyleMark;
        var templates = await db.Set<ChecklistTemplate>().AsNoTracking().Where(t => t.DeletedAt == null)
            .OrderBy(t => t.CreatedAt).ThenBy(t => t.Id)
            .Select(t => new Subject(Kind.Template, t.Id, t.Title, t.Icon != null, t.Icon != null && t.Icon.Contains(mark), t.Version))
            .ToListAsync(ct);
        var templateIds = templates.Select(t => t.Id).ToHashSet();
        var runs = await db.Set<ChecklistRun>().AsNoTracking().Where(r => r.DeletedAt == null)
            .OrderBy(r => r.CreatedAt).ThenBy(r => r.Id)
            .Select(r => new { r.TemplateId, Subject = new Subject(Kind.Run, r.Id, r.Title, r.Icon != null, r.Icon != null && r.Icon.Contains(mark), r.Version) })
            .ToListAsync(ct);
        // Only titles of living templates and runs, filtered in the database.
        var livingTemplates = db.Set<ChecklistTemplate>().Where(t => t.DeletedAt == null).Select(t => (Guid?)t.Id);
        var livingRuns = db.Set<ChecklistRun>().Where(r => r.DeletedAt == null).Select(r => (Guid?)r.Id);
        var sections = await db.Set<ChecklistSection>().AsNoTracking()
            .Where(s => s.DeletedAt == null && (livingTemplates.Contains(s.TemplateId) || livingRuns.Contains(s.RunId)))
            .OrderBy(s => s.CreatedAt).Select(s => s.Title).ToListAsync(ct);
        var items = await db.Set<ChecklistItem>().AsNoTracking()
            .Where(i => i.DeletedAt == null && (livingTemplates.Contains(i.TemplateId) || livingRuns.Contains(i.RunId)))
            .OrderBy(i => i.CreatedAt).Select(i => i.Title).ToListAsync(ct);
        var icons = await db.Set<ChecklistIcon>().AsNoTracking().Where(i => i.DeletedAt == null)
            .Select(i => new Subject(Kind.Text, i.Id, i.Text, i.Icon != null, i.Icon != null && i.Icon.Contains(mark), i.Version))
            .ToListAsync(ct);
        // Drawn without a count also when an app stored the text with one.
        var iconsById = icons.ToDictionary(i => i.Id, i => i with { Name = ChecklistText.Bare(i.Name) });

        return
        [
            .. templates,
            // A run with a living template gets the template's icon (CopyTemplateIconsAsync).
            .. runs.Where(r => r.TemplateId is not { } t || !templateIds.Contains(t)).Select(r => r.Subject),
            .. sections.Concat(items).Select(text => (Id: ChecklistText.IconId(text), Text: ChecklistText.Bare(text))).DistinctBy(t => t.Id)
                .Select(t => iconsById.GetValueOrDefault(t.Id) ?? new Subject(Kind.Text, t.Id, t.Text, false, false, 0)),
        ];
    }

    /// <summary>
    /// Before asking what to draw: runs of a living template that has its icon but they have none (started or restored
    /// while it was not drawn yet, pushed by an app without it) get the template's, without drawing.
    /// </summary>
    protected override async Task<IReadOnlyList<Candidate>> CandidatesAsync(CancellationToken ct)
    {
        await CopyTemplateIconsAsync(ct);
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        return [.. (await SubjectsAsync(db, ct)).Where(s => !s.Current).Select(s => new Candidate(s.Id, s.Name, s.HasIcon, s.Version))];
    }

    private IQueryable<ChecklistRun> RunsMissingTheTemplateIcon(NotesDbContext db) =>
        db.Set<ChecklistRun>().Where(r => r.DeletedAt == null && r.Icon == null && r.TemplateId != null
            && db.Set<ChecklistTemplate>().Any(t => t.Id == r.TemplateId && t.DeletedAt == null && t.Icon != null && t.Icon.Contains(IconSvg.StyleMark)));

    /// <summary>Copies the templates' icons to their runs that have none; the write lock only when there are any.</summary>
    internal async Task<int> CopyTemplateIconsAsync(CancellationToken ct = default)
    {
        await using (var db = await dbFactory.CreateDbContextAsync(ct))
            if (!await RunsMissingTheTemplateIcon(db).AnyAsync(ct)) return 0;
        var response = await sync.PushCurrentAsync(async token =>
        {
            await using var db = await dbFactory.CreateDbContextAsync(token);
            var runs = await RunsMissingTheTemplateIcon(db).AsNoTracking()
                .Join(db.Set<ChecklistTemplate>().AsNoTracking(), r => r.TemplateId, t => t.Id, (r, t) => new { Run = r, t.Icon })
                .ToListAsync(token);
            // Through today's allowlist (the run's handler checks it again): an icon it no longer takes is not copied.
            return [.. runs.Select(x => (x.Run, Icon: IconSvg.Sanitize(x.Icon))).Where(x => x.Icon is not null).Select(x => Icon(ChecklistRun.TypeName, x.Run, x.Icon!))];
        }, ct);
        return response.Results.Count(r => r.Status == PushStatus.Accepted);
    }

    /// <summary>Looked up by id (no need to gather everything): a template, a run, else the icon of a text.</summary>
    protected override async Task<long?> StillMissingAsync(Guid id, CancellationToken ct)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        if (await db.Set<ChecklistTemplate>().AsNoTracking().FirstOrDefaultAsync(t => t.Id == id, ct) is { } template)
            return template.DeletedAt is null && !IconSvg.IsCurrent(template.Icon) ? template.Version : null;
        if (await db.Set<ChecklistRun>().AsNoTracking().FirstOrDefaultAsync(r => r.Id == id, ct) is { } run)
            return run.DeletedAt is null && !IconSvg.IsCurrent(run.Icon) ? run.Version : null;
        var icon = await db.Set<ChecklistIcon>().AsNoTracking().FirstOrDefaultAsync(i => i.Id == id && i.DeletedAt == null, ct);
        return IconSvg.IsCurrent(icon?.Icon) ? null : icon?.Version ?? 0;
    }

    /// <summary>
    /// On the subject as drawn: a template or run renamed meanwhile is drawn anew. Written with the entity's own time, so a
    /// real edit made after it (even offline) still wins.
    /// </summary>
    protected override async Task<bool> StoreAsync(Guid id, string name, string icon, CancellationToken ct)
    {
        var response = await sync.PushCurrentAsync(async token =>
        {
            await using var db = await dbFactory.CreateDbContextAsync(token);
            if (await db.Set<ChecklistTemplate>().AsNoTracking().FirstOrDefaultAsync(t => t.Id == id, token) is { } template)
            {
                if (template.DeletedAt is not null || template.Title != name || IconSvg.IsCurrent(template.Icon)) return [];
                var runs = await db.Set<ChecklistRun>().AsNoTracking().Where(r => r.TemplateId == id && r.DeletedAt == null && r.Icon == null).ToListAsync(token);
                return [Icon(ChecklistTemplate.TypeName, template, icon), .. runs.Select(r => Icon(ChecklistRun.TypeName, r, icon))];
            }
            if (await db.Set<ChecklistRun>().AsNoTracking().FirstOrDefaultAsync(r => r.Id == id, token) is { } run)
                return run.DeletedAt is null && run.Title == name && !IconSvg.IsCurrent(run.Icon) ? [Icon(ChecklistRun.TypeName, run, icon)] : [];
            var stored = await db.Set<ChecklistIcon>().AsNoTracking().FirstOrDefaultAsync(i => i.Id == id, token);
            if (stored is { DeletedAt: null }) return IconSvg.IsCurrent(stored.Icon) ? [] : [Icon(ChecklistIcon.TypeName, stored, icon)];
            // A new entry only while a living template or run still uses the text (renamed or deleted meanwhile: no entry).
            if (ChecklistText.IconId(name) != id || !(await SubjectsAsync(db, token)).Any(s => s.Id == id)) return [];
            var now = SyncTime.Now(Time);
            return [new PushEnvelope(ChecklistIcon.TypeName, id, stored?.Version, now, false, new JsonObject
            {
                ["createdAt"] = JsonFields.Value(now), ["text"] = name.Trim(), ["icon"] = icon,
            })];
        }, ct);
        return response.Results.Any(r => r.Status == PushStatus.Accepted);
    }

    private static PushEnvelope Icon(string type, SyncEntity entity, string icon) =>
        new(type, entity.Id, entity.Version, entity.ModifiedAt, false, new JsonObject { ["icon"] = icon });
}
