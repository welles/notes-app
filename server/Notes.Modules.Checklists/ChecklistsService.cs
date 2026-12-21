using System.Text.Json.Nodes;
using Microsoft.EntityFrameworkCore;
using Notes.Core.Data;
using Notes.Core.Sync;

namespace Notes.Modules.Checklists;

/// <summary>A run in the list: how many of its points are ticked off (done or skipped) of how many.</summary>
public sealed record ChecklistRunSummary(ChecklistRun Run, int Checked, int Total);

/// <summary>What the module's start page shows for a context.</summary>
public sealed record ChecklistOverview(IReadOnlyList<ChecklistRunSummary> Runs, IReadOnlyList<ChecklistTemplate> Templates);

/// <summary>
/// The sections of a template or run in order, each with its points in order. Points without a section, or whose section
/// is gone, come first (<see cref="ChecklistGroup.Section"/> null), shown only when there are any.
/// </summary>
public sealed record ChecklistGroup(ChecklistSection? Section, IReadOnlyList<ChecklistItem> Items)
{
    public int Checked => Items.Count(i => i.IsChecked);
}

/// <summary>The drawn icons of the texts of sections and points, by <see cref="ChecklistText.IconId"/>.</summary>
public sealed record ChecklistIcons(IReadOnlyDictionary<Guid, string> ById)
{
    public static readonly ChecklistIcons None = new(new Dictionary<Guid, string>());

    /// <summary>The icon of a title, null while there is none.</summary>
    public string? Of(string title) => ById.GetValueOrDefault(ChecklistText.IconId(title));
}

/// <summary>A template with its sections and points.</summary>
public sealed record ChecklistTemplateTree(ChecklistTemplate Template, IReadOnlyList<ChecklistGroup> Groups, ChecklistIcons Icons);

/// <summary>
/// A run with its sections and points, and its template if that still exists (<see cref="Template"/>, with
/// <see cref="TemplateItems"/>: its living points by id, to tell which points of the run have a counterpart and whether
/// it differs).
/// </summary>
public sealed record ChecklistRunTree(ChecklistRun Run, ChecklistTemplate? Template, IReadOnlyList<ChecklistGroup> Groups,
    IReadOnlyDictionary<Guid, ChecklistItem> TemplateItems, ChecklistIcons Icons)
{
    public int Checked => Groups.Sum(g => g.Checked);
    public int Total => Groups.Sum(g => g.Items.Count);

    /// <summary>The point of the template a point of the run corresponds to, if both still exist.</summary>
    public ChecklistItem? CounterpartOf(ChecklistItem item) =>
        item.TemplateItemId is { } id ? TemplateItems.GetValueOrDefault(id) : null;

    /// <summary>The counterpart exists but has another title or note ("In Vorlage ändern").</summary>
    public bool DiffersFromTemplate(ChecklistItem item) =>
        CounterpartOf(item) is { } t && (t.Title != item.Title || t.Note != item.Note);
}

/// <summary>Where sections and points belong: a template or a run (exactly one).</summary>
public readonly record struct ChecklistParent(Guid? TemplateId, Guid? RunId)
{
    public static ChecklistParent OfTemplate(Guid id) => new(id, null);
    public static ChecklistParent OfRun(Guid id) => new(null, id);

    public bool IsRun => RunId is not null;
}

/// <summary>A point's state before a tick, to undo it.</summary>
public sealed record ChecklistTick(Guid ItemId, string? State, DateTime? CheckedAt);

/// <summary>
/// Checklist operations for the web UI. Every write is a push through <see cref="SyncService"/> (same rules as the apps),
/// built from what is stored at that moment (<see cref="SyncService.PushCurrentAsync"/>). Sections and points are entities
/// of their own, so ticking on several devices at once never loses a tick.
/// </summary>
public sealed class ChecklistsService(IDbContextFactory<NotesDbContext> dbFactory, SyncService sync, TimeProvider time, Notes.Core.Ai.IStructuredAi ai)
{
    /// <summary>Icons are drawn (an AI key is configured): "Piktogramm neu zeichnen" makes sense.</summary>
    public bool IconsAvailable => ai.Enabled;

    private const double MinGap = 1e-6;

    // ---- Reading ---------------------------------------------------------------------------------------------------

    /// <summary>Runs of a context (most recently started first) with their progress, and templates in manual order.</summary>
    public async Task<ChecklistOverview> OverviewAsync(Guid contextId, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var runs = await db.Set<ChecklistRun>().AsNoTracking().Where(r => r.ContextId == contextId && r.DeletedAt == null)
            .OrderByDescending(r => r.CreatedAt).ToListAsync(ct);
        var runIds = runs.Select(r => r.Id).ToList();
        var counts = (await db.Set<ChecklistItem>().AsNoTracking()
                .Where(i => i.RunId != null && runIds.Contains(i.RunId.Value) && i.DeletedAt == null)
                .Select(i => new { i.RunId, i.State }).ToListAsync(ct))
            .GroupBy(i => i.RunId!.Value)
            .ToDictionary(g => g.Key, g => (Checked: g.Count(i => ChecklistStates.IsChecked(i.State)), Total: g.Count()));
        var templates = await db.Set<ChecklistTemplate>().AsNoTracking().Where(t => t.ContextId == contextId && t.DeletedAt == null)
            .OrderBy(t => t.Position).ThenBy(t => t.CreatedAt).ToListAsync(ct);
        return new(
            [.. runs.Select(r => counts.TryGetValue(r.Id, out var c) ? new ChecklistRunSummary(r, c.Checked, c.Total) : new ChecklistRunSummary(r, 0, 0))],
            templates);
    }

    public async Task<ChecklistTemplate?> GetTemplateAsync(Guid id, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        return await db.Set<ChecklistTemplate>().AsNoTracking().FirstOrDefaultAsync(t => t.Id == id, ct);
    }

    public async Task<ChecklistRun?> GetRunAsync(Guid id, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        return await db.Set<ChecklistRun>().AsNoTracking().FirstOrDefaultAsync(r => r.Id == id, ct);
    }

    /// <summary>A living template with its sections and points; null if it is gone.</summary>
    public async Task<ChecklistTemplateTree?> TemplateTreeAsync(Guid id, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        if (await db.Set<ChecklistTemplate>().AsNoTracking().FirstOrDefaultAsync(t => t.Id == id && t.DeletedAt == null, ct) is not { } template) return null;
        var groups = await GroupsAsync(db, ChecklistParent.OfTemplate(id), ct);
        return new(template, groups, await IconsAsync(db, groups, ct));
    }

    /// <summary>A living run with its sections and points (and its template's points); null if it is gone.</summary>
    public async Task<ChecklistRunTree?> RunTreeAsync(Guid id, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        if (await db.Set<ChecklistRun>().AsNoTracking().FirstOrDefaultAsync(r => r.Id == id && r.DeletedAt == null, ct) is not { } run) return null;
        var template = await LivingTemplateAsync(db, run, ct);
        var templateItems = template is null ? new Dictionary<Guid, ChecklistItem>()
            : await db.Set<ChecklistItem>().AsNoTracking().Where(i => i.TemplateId == template.Id && i.DeletedAt == null).ToDictionaryAsync(i => i.Id, ct);
        var groups = await GroupsAsync(db, ChecklistParent.OfRun(id), ct);
        return new(run, template, groups, templateItems, await IconsAsync(db, groups, ct));
    }

    private static async Task<ChecklistTemplate?> LivingTemplateAsync(NotesDbContext db, ChecklistRun run, CancellationToken ct) =>
        run.TemplateId is { } templateId
            ? await db.Set<ChecklistTemplate>().AsNoTracking().FirstOrDefaultAsync(t => t.Id == templateId && t.DeletedAt == null, ct)
            : null;

    private static async Task<ChecklistIcons> IconsAsync(NotesDbContext db, IReadOnlyList<ChecklistGroup> groups, CancellationToken ct)
    {
        var ids = groups.SelectMany(g => g.Items.Select(i => i.Title).Concat(g.Section is { } s ? [s.Title] : [])).Select(ChecklistText.IconId).Distinct().ToList();
        if (ids.Count == 0) return ChecklistIcons.None;
        return new(await db.Set<ChecklistIcon>().AsNoTracking().Where(i => ids.Contains(i.Id) && i.DeletedAt == null && i.Icon != null)
            .ToDictionaryAsync(i => i.Id, i => i.Icon!, ct));
    }

    // ---- Icons -----------------------------------------------------------------------------------------------------

    /// <summary>
    /// "Piktogramm neu zeichnen" for a template (its runs keep theirs). Written also when there is no icon (its drawing
    /// failed): the new version lets the painter try again at once.
    /// </summary>
    public Task RedrawTemplateIconAsync(Guid id, CancellationToken ct = default) =>
        EditAsync<ChecklistTemplate>(id, _ => new JsonObject { ["icon"] = null }, ct);

    /// <summary>"Piktogramm neu zeichnen" for a run without a template (one with a template shows the template's).</summary>
    public Task RedrawRunIconAsync(Guid id, CancellationToken ct = default) =>
        EditAsync<ChecklistRun>(id, _ => new JsonObject { ["icon"] = null }, ct);

    /// <summary>
    /// "Piktogramm neu zeichnen" for a section or point: anew for this text everywhere. Also when there is no icon yet (its
    /// drawing failed): the entry is made or written again, its new version lets the painter try afresh.
    /// </summary>
    public Task RedrawTextIconAsync(string text, CancellationToken ct = default) =>
        PushAsync(async (db, now, c) =>
        {
            var id = ChecklistText.IconId(text);
            var stored = await db.Set<ChecklistIcon>().AsNoTracking().FirstOrDefaultAsync(i => i.Id == id, c);
            return stored is { DeletedAt: null }
                ? [Edit(ChecklistIcon.TypeName, stored, now, new JsonObject { ["icon"] = null })]
                : [new PushEnvelope(ChecklistIcon.TypeName, id, stored?.Version, now, false, new JsonObject
                {
                    ["createdAt"] = JsonFields.Value(now), ["text"] = ChecklistText.Bare(CleanTitle(text)), ["icon"] = null,
                })];
        }, ct);

    private static IQueryable<ChecklistSection> SectionsOf(NotesDbContext db, ChecklistParent parent) =>
        db.Set<ChecklistSection>().AsNoTracking().Where(s => s.DeletedAt == null && s.TemplateId == parent.TemplateId && s.RunId == parent.RunId);

    private static IQueryable<ChecklistItem> ItemsOf(NotesDbContext db, ChecklistParent parent) =>
        db.Set<ChecklistItem>().AsNoTracking().Where(i => i.DeletedAt == null && i.TemplateId == parent.TemplateId && i.RunId == parent.RunId);

    private static async Task<IReadOnlyList<ChecklistGroup>> GroupsAsync(NotesDbContext db, ChecklistParent parent, CancellationToken ct)
    {
        var sections = await SectionsOf(db, parent).ToListAsync(ct);
        var items = await ItemsOf(db, parent).ToListAsync(ct);
        return Group(sections, items);
    }

    internal static IReadOnlyList<ChecklistGroup> Group(IReadOnlyList<ChecklistSection> sections, IReadOnlyList<ChecklistItem> items)
    {
        var ordered = sections.OrderBy(s => s.Position).ThenBy(s => s.CreatedAt).ToList();
        var known = ordered.Select(s => s.Id).ToHashSet();
        var bySection = items.GroupBy(i => i.SectionId is { } s && known.Contains(s) ? s : (Guid?)null)
            .ToDictionary(g => g.Key ?? Guid.Empty, g => (IReadOnlyList<ChecklistItem>)[.. g.OrderBy(i => i.Position).ThenBy(i => i.CreatedAt)]);
        var groups = new List<ChecklistGroup>();
        if (bySection.TryGetValue(Guid.Empty, out var loose)) groups.Add(new(null, loose));
        groups.AddRange(ordered.Select(s => new ChecklistGroup(s, bySection.GetValueOrDefault(s.Id) ?? [])));
        return groups;
    }

    // ---- Templates -------------------------------------------------------------------------------------------------

    /// <summary>A new, empty template at the end of the context's list.</summary>
    public async Task<Guid> CreateTemplateAsync(Guid contextId, string title, CancellationToken ct = default)
    {
        var clean = CleanTitle(title);
        var id = Guid.CreateVersion7();
        await PushAsync(async (db, now, c) =>
        {
            var position = await EndOfTemplatesAsync(db, contextId, c);
            return [New(ChecklistTemplate.TypeName, id, now, new JsonObject
            {
                ["contextId"] = contextId.ToString(), ["title"] = clean, ["icon"] = null, ["position"] = position,
            })];
        }, ct);
        return id;
    }

    public Task RenameTemplateAsync(Guid id, string title, CancellationToken ct = default)
    {
        var clean = CleanTitle(title);
        return EditAsync<ChecklistTemplate>(id, t => t.Title == clean ? null : new JsonObject { ["title"] = clean }, ct);
    }

    /// <summary>Into another context: only the template, its runs stay where they are.</summary>
    public Task MoveTemplateAsync(Guid id, Guid contextId, CancellationToken ct = default) =>
        PushAsync(async (db, now, c) =>
        {
            if (await db.Set<ChecklistTemplate>().AsNoTracking().FirstOrDefaultAsync(t => t.Id == id && t.DeletedAt == null, c) is not { } template
                || template.ContextId == contextId) return [];
            var position = await EndOfTemplatesAsync(db, contextId, c);
            return [Edit(ChecklistTemplate.TypeName, template, now, new JsonObject { ["contextId"] = contextId.ToString(), ["position"] = position })];
        }, ct);

    /// <summary>
    /// Deletes the template (it goes to the trash). Its sections and points stay as they are, so it comes back whole; they
    /// are deleted once it has left the trash (<see cref="ChecklistCleanup"/>). Runs started from it stay.
    /// </summary>
    public Task<bool> DeleteTemplateAsync(Guid id, CancellationToken ct = default) => DeleteAsync<ChecklistTemplate>(id, ct);

    /// <summary>Moves a template between two others of its context (manual order).</summary>
    public Task ReorderTemplateAsync(Guid id, Guid? after, Guid? before, CancellationToken ct = default) =>
        PushAsync(async (db, now, c) =>
        {
            if (await db.Set<ChecklistTemplate>().AsNoTracking().FirstOrDefaultAsync(t => t.Id == id && t.DeletedAt == null, c) is not { } template) return [];
            var others = await db.Set<ChecklistTemplate>().AsNoTracking()
                .Where(t => t.ContextId == template.ContextId && t.DeletedAt == null && t.Id != id)
                .OrderBy(t => t.Position).ThenBy(t => t.CreatedAt).ToListAsync(c);
            return Place(ChecklistTemplate.TypeName, template, template.Position, others, t => t.Position, after, before, now);
        }, ct);

    private static async Task<double> EndOfTemplatesAsync(NotesDbContext db, Guid contextId, CancellationToken ct) =>
        (await db.Set<ChecklistTemplate>().AsNoTracking().Where(t => t.ContextId == contextId && t.DeletedAt == null)
            .Select(t => (double?)t.Position).MaxAsync(ct) ?? -1) + 1;

    // ---- Runs ------------------------------------------------------------------------------------------------------

    /// <summary>
    /// "Lauf starten": a copy of the template (its sections and points as they are now, nothing ticked off), in the
    /// template's context. Null if the template is gone.
    /// </summary>
    public async Task<Guid?> StartRunAsync(Guid templateId, string title, CancellationToken ct = default)
    {
        var clean = CleanTitle(title);
        var id = Guid.CreateVersion7();
        var started = false;
        await PushAsync(async (db, now, c) =>
        {
            if (await db.Set<ChecklistTemplate>().AsNoTracking().FirstOrDefaultAsync(t => t.Id == templateId && t.DeletedAt == null, c) is not { } template) return [];
            var groups = await GroupsAsync(db, ChecklistParent.OfTemplate(templateId), c);
            var entries = new List<PushEnvelope>
            {
                New(ChecklistRun.TypeName, id, now, new JsonObject
                {
                    ["contextId"] = template.ContextId.ToString(), ["templateId"] = templateId.ToString(), ["title"] = clean, ["icon"] = CopyIcon(template.Icon),
                }),
            };
            foreach (var group in groups)
            {
                Guid? sectionId = null;
                if (group.Section is { } section)
                {
                    sectionId = Guid.CreateVersion7();
                    entries.Add(NewSection(sectionId.Value, ChecklistParent.OfRun(id), section.Title, section.Position, section.Id, now));
                }
                entries.AddRange(group.Items.Select(item =>
                    NewItem(Guid.CreateVersion7(), ChecklistParent.OfRun(id), sectionId, item.Title, item.Note, item.Position, item.Id, now)));
            }
            started = true;
            return entries;
        }, ct);
        return started ? id : null;
    }

    /// <summary>"Leerer Lauf": a quick checklist without a template.</summary>
    public async Task<Guid> CreateEmptyRunAsync(Guid contextId, string title, CancellationToken ct = default)
    {
        var clean = CleanTitle(title);
        var id = Guid.CreateVersion7();
        await PushAsync((_, now, _) => Task.FromResult<IReadOnlyList<PushEnvelope>>([New(ChecklistRun.TypeName, id, now, new JsonObject
        {
            ["contextId"] = contextId.ToString(), ["templateId"] = null, ["title"] = clean, ["icon"] = null,
        })]), ct);
        return id;
    }

    public Task RenameRunAsync(Guid id, string title, CancellationToken ct = default)
    {
        var clean = CleanTitle(title);
        return EditAsync<ChecklistRun>(id, r => r.Title == clean ? null : new JsonObject { ["title"] = clean }, ct);
    }

    /// <summary>
    /// "Abschließen": the run is deleted and goes to the trash (with its ticks, it comes back whole from there). Its sections
    /// and points are deleted once it has left the trash (<see cref="ChecklistCleanup"/>).
    /// </summary>
    public Task<bool> CloseRunAsync(Guid id, CancellationToken ct = default) => DeleteAsync<ChecklistRun>(id, ct);

    /// <summary>
    /// "Als Vorlage speichern": a new template (at the end of the context's list) with the run's sections and points,
    /// nothing ticked off; the run is linked to it, point by point. Null if the run is gone.
    /// </summary>
    public async Task<Guid?> SaveAsTemplateAsync(Guid runId, string title, CancellationToken ct = default)
    {
        var clean = CleanTitle(title);
        var id = Guid.CreateVersion7();
        var saved = false;
        await PushAsync(async (db, now, c) =>
        {
            if (await db.Set<ChecklistRun>().AsNoTracking().FirstOrDefaultAsync(r => r.Id == runId && r.DeletedAt == null, c) is not { } run) return [];
            var groups = await GroupsAsync(db, ChecklistParent.OfRun(runId), c);
            var entries = new List<PushEnvelope>
            {
                New(ChecklistTemplate.TypeName, id, now, new JsonObject
                {
                    ["contextId"] = run.ContextId.ToString(), ["title"] = clean, ["icon"] = CopyIcon(run.Icon), ["position"] = await EndOfTemplatesAsync(db, run.ContextId, c),
                }),
                Edit(ChecklistRun.TypeName, run, now, new JsonObject { ["templateId"] = id.ToString() }),
            };
            foreach (var group in groups)
            {
                Guid? sectionId = null;
                if (group.Section is { } section)
                {
                    sectionId = Guid.CreateVersion7();
                    entries.Add(NewSection(sectionId.Value, ChecklistParent.OfTemplate(id), section.Title, section.Position, null, now));
                    entries.Add(Edit(ChecklistSection.TypeName, section, now, new JsonObject { ["templateSectionId"] = sectionId.ToString() }));
                }
                foreach (var item in group.Items)
                {
                    var itemId = Guid.CreateVersion7();
                    entries.Add(NewItem(itemId, ChecklistParent.OfTemplate(id), sectionId, item.Title, item.Note, item.Position, null, now));
                    entries.Add(Edit(ChecklistItem.TypeName, item, now, new JsonObject { ["templateItemId"] = itemId.ToString() }));
                }
            }
            saved = true;
            return entries;
        }, ct);
        return saved ? id : null;
    }

    // ---- Ticking off -----------------------------------------------------------------------------------------------

    /// <summary>
    /// Sets a point of a run to <paramref name="state"/> (null = open again, <see cref="ChecklistStates.Done"/>,
    /// <see cref="ChecklistStates.Skipped"/>). Returns what it was before (for "Rückgängig"), null if the point is gone.
    /// </summary>
    public async Task<ChecklistTick?> SetStateAsync(Guid itemId, string? state, CancellationToken ct = default)
    {
        ChecklistTick? before = null;
        await PushAsync(async (db, now, c) =>
        {
            if (await db.Set<ChecklistItem>().AsNoTracking().FirstOrDefaultAsync(i => i.Id == itemId && i.DeletedAt == null && i.RunId != null, c) is not { } item) return [];
            before = new(item.Id, item.State, item.CheckedAt);
            if (item.State == state) return [];
            return [Edit(ChecklistItem.TypeName, item, now, StateData(state, state is null ? null : now))];
        }, ct);
        return before;
    }

    /// <summary>"Rückgängig" after ticks: each point back to the state it had.</summary>
    public Task UndoAsync(IReadOnlyCollection<ChecklistTick> ticks, CancellationToken ct = default) =>
        PushAsync(async (db, now, c) =>
        {
            var ids = ticks.Select(t => t.ItemId).ToList();
            var items = await db.Set<ChecklistItem>().AsNoTracking().Where(i => ids.Contains(i.Id) && i.DeletedAt == null).ToDictionaryAsync(i => i.Id, c);
            return [.. ticks.Where(t => items.TryGetValue(t.ItemId, out var i) && (i.State != t.State || i.CheckedAt != t.CheckedAt))
                .Select(t => Edit(ChecklistItem.TypeName, items[t.ItemId], now, StateData(t.State, t.CheckedAt)))];
        }, ct);

    /// <summary>
    /// "Alle offenen: nicht zutreffend" for a section of a run (null = the points above the first section). Returns the
    /// ticks for "Rückgängig".
    /// </summary>
    public async Task<IReadOnlyList<ChecklistTick>> SkipOpenAsync(Guid runId, Guid? sectionId, CancellationToken ct = default)
    {
        var ticks = new List<ChecklistTick>();
        await PushAsync(async (db, now, c) =>
        {
            var group = (await GroupsAsync(db, ChecklistParent.OfRun(runId), c)).FirstOrDefault(g => g.Section?.Id == sectionId);
            if (group is null) return [];
            var open = group.Items.Where(i => !i.IsChecked).ToList();
            ticks.AddRange(open.Select(i => new ChecklistTick(i.Id, i.State, i.CheckedAt)));
            return [.. open.Select(i => Edit(ChecklistItem.TypeName, i, now, StateData(ChecklistStates.Skipped, now)))];
        }, ct);
        return ticks;
    }

    private static JsonObject StateData(string? state, DateTime? checkedAt) =>
        new() { ["state"] = state, ["checkedAt"] = JsonFields.Value(checkedAt) };

    // ---- Sections --------------------------------------------------------------------------------------------------

    /// <summary>
    /// A new section at the end. In a run with <paramref name="alsoInTemplate"/> (and a template that still exists) it is
    /// added to the template too, at the end, and linked. Null if the template or run is gone.
    /// </summary>
    public async Task<Guid?> AddSectionAsync(ChecklistParent parent, string title, bool alsoInTemplate = false, CancellationToken ct = default)
    {
        var clean = CleanTitle(title);
        var id = Guid.CreateVersion7();
        var added = false;
        await PushAsync(async (db, now, c) =>
        {
            if (!await ExistsAsync(db, parent, c)) return [];
            var entries = new List<PushEnvelope>();
            Guid? templateSectionId = null;
            if (alsoInTemplate && parent.RunId is { } runId && await LivingTemplateAsync(db, await db.Set<ChecklistRun>().AsNoTracking().FirstAsync(r => r.Id == runId, c), c) is { } template)
            {
                templateSectionId = Guid.CreateVersion7();
                entries.Add(NewSection(templateSectionId.Value, ChecklistParent.OfTemplate(template.Id), clean, await EndOfSectionsAsync(db, ChecklistParent.OfTemplate(template.Id), c), null, now));
            }
            entries.Add(NewSection(id, parent, clean, await EndOfSectionsAsync(db, parent, c), templateSectionId, now));
            added = true;
            return entries;
        }, ct);
        return added ? id : null;
    }

    /// <summary>Renames a section (of this template or run only).</summary>
    public Task RenameSectionAsync(Guid id, string title, CancellationToken ct = default)
    {
        var clean = CleanTitle(title);
        return EditAsync<ChecklistSection>(id, s => s.Title == clean ? null : new JsonObject { ["title"] = clean }, ct);
    }

    /// <summary>Deletes a section with its points.</summary>
    public Task DeleteSectionAsync(Guid id, CancellationToken ct = default) =>
        PushAsync(async (db, now, c) =>
        {
            if (await db.Set<ChecklistSection>().AsNoTracking().FirstOrDefaultAsync(s => s.Id == id && s.DeletedAt == null, c) is not { } section) return [];
            var items = await ItemsOf(db, new ChecklistParent(section.TemplateId, section.RunId)).Where(i => i.SectionId == id).ToListAsync(c);
            return [.. items.Select(i => Remove(ChecklistItem.TypeName, i, now)), Remove(ChecklistSection.TypeName, section, now)];
        }, ct);

    /// <summary>Moves a section one place up (-1) or down (+1).</summary>
    public Task MoveSectionAsync(Guid id, int direction, CancellationToken ct = default) =>
        PushAsync(async (db, now, c) =>
        {
            if (await db.Set<ChecklistSection>().AsNoTracking().FirstOrDefaultAsync(s => s.Id == id && s.DeletedAt == null, c) is not { } section) return [];
            var all = await SectionsOf(db, new ChecklistParent(section.TemplateId, section.RunId)).OrderBy(s => s.Position).ThenBy(s => s.CreatedAt).ToListAsync(c);
            var index = all.FindIndex(s => s.Id == id);
            var target = index + Math.Sign(direction);
            if (target < 0 || target >= all.Count) return [];
            var others = all.Where(s => s.Id != id).ToList();
            // Between the neighbours on the side it moves to.
            (Guid? after, Guid? before) = direction < 0
                ? (target > 0 ? all[target - 1].Id : (Guid?)null, (Guid?)all[target].Id)
                : ((Guid?)all[target].Id, target + 1 < all.Count ? all[target + 1].Id : (Guid?)null);
            return Place(ChecklistSection.TypeName, section, section.Position, others, s => s.Position, after, before, now);
        }, ct);

    private static async Task<double> EndOfSectionsAsync(NotesDbContext db, ChecklistParent parent, CancellationToken ct) =>
        (await SectionsOf(db, parent).Select(s => (double?)s.Position).MaxAsync(ct) ?? -1) + 1;

    // ---- Points ----------------------------------------------------------------------------------------------------

    /// <summary>
    /// A new point at the end of a section (null = above the first section). In a run with <paramref name="alsoInTemplate"/>
    /// (and a template that still exists) it is added to the template too (<see cref="AdoptAsync"/>). Null if the template
    /// or run is gone.
    /// </summary>
    public async Task<Guid?> AddItemAsync(ChecklistParent parent, Guid? sectionId, string title, bool alsoInTemplate = false, CancellationToken ct = default)
    {
        var clean = CleanTitle(title);
        var id = Guid.CreateVersion7();
        var added = false;
        await PushAsync(async (db, now, c) =>
        {
            if (!await ExistsAsync(db, parent, c)) return [];
            var group = (await GroupsAsync(db, parent, c)).FirstOrDefault(g => g.Section?.Id == sectionId);
            if (group is null && sectionId is not null) return []; // the section is gone
            var items = group?.Items ?? [];
            var position = items.Count > 0 ? items[^1].Position + 1 : 0;
            var entries = new List<PushEnvelope>();
            Guid? templateItemId = null;
            if (alsoInTemplate && parent.RunId is { } runId)
            {
                var run = await db.Set<ChecklistRun>().AsNoTracking().FirstAsync(r => r.Id == runId, c);
                if (await LivingTemplateAsync(db, run, c) is { } template)
                {
                    templateItemId = Guid.CreateVersion7();
                    entries.AddRange(await IntoTemplateAsync(db, run, template, group?.Section, items, templateItemId.Value, clean, null, now, c));
                }
            }
            entries.Add(NewItem(id, parent, sectionId, clean, null, position, templateItemId, now));
            added = true;
            return entries;
        }, ct);
        return added ? id : null;
    }

    /// <summary>Title and note of a point (of this template or run only).</summary>
    public Task UpdateItemAsync(Guid id, string title, string? note, CancellationToken ct = default)
    {
        var clean = CleanTitle(title);
        var cleanNote = string.IsNullOrWhiteSpace(note) ? null : note.TrimEnd();
        if (cleanNote is { Length: > ChecklistLimits.MaxNoteLength }) throw new ArgumentException("Note is too long.", nameof(note));
        return EditAsync<ChecklistItem>(id, i =>
        {
            var data = new JsonObject();
            if (i.Title != clean) data["title"] = clean;
            if (i.Note != cleanNote) data["note"] = cleanNote;
            return data.Count == 0 ? null : data;
        }, ct);
    }

    public Task<bool> DeleteItemAsync(Guid id, CancellationToken ct = default) => DeleteAsync<ChecklistItem>(id, ct);

    /// <summary>Brings a deleted point back ("Rückgängig" after deleting).</summary>
    public Task RestoreItemAsync(Guid id, CancellationToken ct = default) =>
        PushAsync(async (db, now, c) =>
            await db.Set<ChecklistItem>().AsNoTracking().FirstOrDefaultAsync(i => i.Id == id && i.DeletedAt != null, c) is { } item
                ? [new PushEnvelope(ChecklistItem.TypeName, id, item.Version, now, false, [])]
                : [], ct);

    /// <summary>
    /// Moves a point of a template or run into a section (null = above the first section), between two points of it.
    /// </summary>
    public Task MoveItemAsync(Guid id, Guid? sectionId, Guid? after, Guid? before, CancellationToken ct = default) =>
        PushAsync(async (db, now, c) =>
        {
            if (await db.Set<ChecklistItem>().AsNoTracking().FirstOrDefaultAsync(i => i.Id == id && i.DeletedAt == null, c) is not { } item) return [];
            var group = (await GroupsAsync(db, new ChecklistParent(item.TemplateId, item.RunId), c)).FirstOrDefault(g => g.Section?.Id == sectionId);
            if (group is null && sectionId is not null) return [];
            var others = (group?.Items ?? []).Where(i => i.Id != id).ToList();
            var entries = Place(ChecklistItem.TypeName, item, item.Position, others, i => i.Position, after, before, now, force: item.SectionId != sectionId);
            // The point's own entry carries the section too.
            var own = entries.FindIndex(e => e.Id == id);
            if (item.SectionId != sectionId)
            {
                var data = own >= 0 ? entries[own].Data! : new JsonObject();
                data["sectionId"] = sectionId?.ToString();
                if (own < 0) entries.Add(Edit(ChecklistItem.TypeName, item, now, data));
            }
            return entries;
        }, ct);

    // ---- Run and template ------------------------------------------------------------------------------------------

    /// <summary>
    /// "In Vorlage übernehmen": a point of a run without a counterpart in its template gets one, in the template's section
    /// that corresponds to its own (made if missing), right after the counterpart of the nearest point before it (else at
    /// the end of that section). False if there is no template or the point has a counterpart already.
    /// </summary>
    public async Task<bool> AdoptAsync(Guid runItemId, CancellationToken ct = default)
    {
        var adopted = false;
        await PushAsync(async (db, now, c) =>
        {
            if (await RunItemContextAsync(db, runItemId, c) is not (var run, var template, var item, var group) || template is null) return [];
            if (item.TemplateItemId is { } existing && await db.Set<ChecklistItem>().AsNoTracking().AnyAsync(i => i.Id == existing && i.TemplateId == template.Id && i.DeletedAt == null, c))
                return [];
            var templateItemId = Guid.CreateVersion7();
            var before = group.Items.TakeWhile(i => i.Id != item.Id).ToList();
            var entries = await IntoTemplateAsync(db, run, template, group.Section, before, templateItemId, item.Title, item.Note, now, c);
            entries.Add(Edit(ChecklistItem.TypeName, item, now, new JsonObject { ["templateItemId"] = templateItemId.ToString() }));
            adopted = true;
            return entries;
        }, ct);
        return adopted;
    }

    /// <summary>"In Vorlage ändern": the counterpart in the template gets the point's title and note.</summary>
    public async Task<bool> UpdateInTemplateAsync(Guid runItemId, CancellationToken ct = default)
    {
        var updated = false;
        await PushAsync(async (db, now, c) =>
        {
            if (await CounterpartAsync(db, runItemId, c) is not (var item, var counterpart)) return [];
            var data = new JsonObject();
            if (counterpart.Title != item.Title) data["title"] = item.Title;
            if (counterpart.Note != item.Note) data["note"] = item.Note;
            if (data.Count == 0) return [];
            updated = true;
            return [Edit(ChecklistItem.TypeName, counterpart, now, data)];
        }, ct);
        return updated;
    }

    /// <summary>"Aus Vorlage entfernen": the counterpart in the template is deleted; the point of the run stays.</summary>
    public async Task<bool> RemoveFromTemplateAsync(Guid runItemId, CancellationToken ct = default)
    {
        var removed = false;
        await PushAsync(async (db, now, c) =>
        {
            if (await CounterpartAsync(db, runItemId, c) is not (_, var counterpart)) return [];
            removed = true;
            return [Remove(ChecklistItem.TypeName, counterpart, now)];
        }, ct);
        return removed;
    }

    private static async Task<(ChecklistRun Run, ChecklistTemplate? Template, ChecklistItem Item, ChecklistGroup Group)?> RunItemContextAsync(
        NotesDbContext db, Guid runItemId, CancellationToken ct)
    {
        if (await db.Set<ChecklistItem>().AsNoTracking().FirstOrDefaultAsync(i => i.Id == runItemId && i.DeletedAt == null && i.RunId != null, ct) is not { } item
            || await db.Set<ChecklistRun>().AsNoTracking().FirstOrDefaultAsync(r => r.Id == item.RunId && r.DeletedAt == null, ct) is not { } run) return null;
        var group = (await GroupsAsync(db, ChecklistParent.OfRun(run.Id), ct)).First(g => g.Items.Any(i => i.Id == runItemId));
        return (run, await LivingTemplateAsync(db, run, ct), item, group);
    }

    private static async Task<(ChecklistItem Item, ChecklistItem Counterpart)?> CounterpartAsync(NotesDbContext db, Guid runItemId, CancellationToken ct)
    {
        if (await RunItemContextAsync(db, runItemId, ct) is not (_, var template, var item, _) || template is null || item.TemplateItemId is not { } counterpartId) return null;
        return await db.Set<ChecklistItem>().AsNoTracking().FirstOrDefaultAsync(i => i.Id == counterpartId && i.TemplateId == template.Id && i.DeletedAt == null, ct) is { } counterpart
            ? (item, counterpart) : null;
    }

    /// <summary>
    /// Entries that add point <paramref name="templateItemId"/> to the template: into the template's section for
    /// <paramref name="runSection"/> (made and linked if missing), after the counterpart of the last of
    /// <paramref name="runItemsBefore"/> that has one there, else at the end of that section.
    /// </summary>
    private async Task<List<PushEnvelope>> IntoTemplateAsync(NotesDbContext db, ChecklistRun run, ChecklistTemplate template, ChecklistSection? runSection,
        IReadOnlyList<ChecklistItem> runItemsBefore, Guid templateItemId, string title, string? note, DateTime now, CancellationToken ct)
    {
        var entries = new List<PushEnvelope>();
        var templateParent = ChecklistParent.OfTemplate(template.Id);
        var templateGroups = await GroupsAsync(db, templateParent, ct);
        Guid? templateSectionId = null;
        if (runSection is not null)
        {
            if (runSection.TemplateSectionId is { } linked && templateGroups.Any(g => g.Section?.Id == linked)) templateSectionId = linked;
            else
            {
                templateSectionId = Guid.CreateVersion7();
                var templateSections = templateGroups.Where(g => g.Section is not null).Select(g => g.Section!).ToList();
                // After the template's counterpart of the nearest section before it in the run, else first.
                var runSections = await SectionsOf(db, ChecklistParent.OfRun(run.Id)).OrderBy(s => s.Position).ThenBy(s => s.CreatedAt).ToListAsync(ct);
                var anchor = runSections.TakeWhile(s => s.Id != runSection.Id).Reverse()
                    .Select(s => templateSections.FirstOrDefault(t => t.Id == s.TemplateSectionId)).FirstOrDefault(t => t is not null);
                var (position, renumber) = Insert(ChecklistSection.TypeName, templateSections, s => s.Position,
                    anchor is null ? 0 : templateSections.IndexOf(anchor) + 1, now);
                entries.AddRange(renumber);
                entries.Add(NewSection(templateSectionId.Value, templateParent, runSection.Title, position, null, now));
                entries.Add(Edit(ChecklistSection.TypeName, runSection, now, new JsonObject { ["templateSectionId"] = templateSectionId.ToString() }));
            }
        }
        var targetItems = templateGroups.FirstOrDefault(g => g.Section?.Id == templateSectionId)?.Items.ToList() ?? [];
        var after = runItemsBefore.Reverse().Select(i => targetItems.FirstOrDefault(t => t.Id == i.TemplateItemId)).FirstOrDefault(t => t is not null);
        var (itemPosition, renumberItems) = Insert(ChecklistItem.TypeName, targetItems, i => i.Position,
            after is null ? targetItems.Count : targetItems.IndexOf(after) + 1, now);
        entries.AddRange(renumberItems);
        entries.Add(NewItem(templateItemId, templateParent, templateSectionId, title, note, itemPosition, null, now));
        return entries;
    }

    // ---- Helpers ---------------------------------------------------------------------------------------------------

    private static string CleanTitle(string title)
    {
        var clean = title.Trim().Replace('\n', ' ');
        if (clean.Length == 0) throw new ArgumentException("Title is empty.", nameof(title));
        return clean.Length > ChecklistLimits.MaxTitleLength ? clean[..ChecklistLimits.MaxTitleLength] : clean;
    }

    private static async Task<bool> ExistsAsync(NotesDbContext db, ChecklistParent parent, CancellationToken ct) => parent switch
    {
        { TemplateId: { } t, RunId: null } => await db.Set<ChecklistTemplate>().AnyAsync(x => x.Id == t && x.DeletedAt == null, ct),
        { RunId: { } r, TemplateId: null } => await db.Set<ChecklistRun>().AnyAsync(x => x.Id == r && x.DeletedAt == null, ct),
        _ => false,
    };

    /// <summary>
    /// Pushes what <paramref name="build"/> makes of the current state. Throws <see cref="SyncRejectedException"/> when an entry is
    /// rejected (e.g. its context is gone): callers report success only after this returned.
    /// </summary>
    private async Task PushAsync(Func<NotesDbContext, DateTime, CancellationToken, Task<IReadOnlyList<PushEnvelope>>> build, CancellationToken ct)
    {
        var response = await sync.PushCurrentAsync(async c =>
        {
            await using var db = await dbFactory.CreateDbContextAsync(c);
            return await build(db, SyncTime.Now(time), c);
        }, ct);
        if (response.Results.Any(r => r.Status == PushStatus.Rejected)) throw new SyncRejectedException(response.Results);
    }

    /// <summary>An icon copied to another entity: what the allowlist takes now (a stored one may predate a stricter one).</summary>
    private static string? CopyIcon(string? icon) => icon is null ? null : Notes.Core.Ai.IconSvg.Sanitize(icon);

    private Task EditAsync<T>(Guid id, Func<T, JsonObject?> change, CancellationToken ct) where T : SyncEntity =>
        PushAsync(async (db, now, c) =>
            await db.Set<T>().AsNoTracking().FirstOrDefaultAsync(e => e.Id == id && e.DeletedAt == null, c) is { } entity && change(entity) is { } data
                ? [Edit(SyncEntityTypeAttribute.Of(typeof(T)), entity, now, data)]
                : [], ct);

    private async Task<bool> DeleteAsync<T>(Guid id, CancellationToken ct) where T : SyncEntity
    {
        var deleted = false;
        await PushAsync(async (db, now, c) =>
        {
            if (await db.Set<T>().AsNoTracking().FirstOrDefaultAsync(e => e.Id == id && e.DeletedAt == null, c) is not { } entity) return [];
            deleted = true;
            return [Remove(SyncEntityTypeAttribute.Of(typeof(T)), entity, now)];
        }, ct);
        return deleted;
    }

    private static PushEnvelope New(string type, Guid id, DateTime now, JsonObject data)
    {
        data["createdAt"] = JsonFields.Value(now);
        return new(type, id, null, now, false, data);
    }

    private static PushEnvelope Edit(string type, SyncEntity entity, DateTime now, JsonObject data) => new(type, entity.Id, entity.Version, now, false, data);

    private static PushEnvelope Remove(string type, SyncEntity entity, DateTime now) => new(type, entity.Id, entity.Version, now, true, null);

    private static PushEnvelope NewSection(Guid id, ChecklistParent parent, string title, double position, Guid? templateSectionId, DateTime now) =>
        New(ChecklistSection.TypeName, id, now, new JsonObject
        {
            ["templateId"] = parent.TemplateId?.ToString(), ["runId"] = parent.RunId?.ToString(), ["templateSectionId"] = templateSectionId?.ToString(),
            ["title"] = title, ["position"] = position,
        });

    private static PushEnvelope NewItem(Guid id, ChecklistParent parent, Guid? sectionId, string title, string? note, double position, Guid? templateItemId, DateTime now) =>
        New(ChecklistItem.TypeName, id, now, new JsonObject
        {
            ["templateId"] = parent.TemplateId?.ToString(), ["runId"] = parent.RunId?.ToString(), ["sectionId"] = sectionId?.ToString(),
            ["templateItemId"] = templateItemId?.ToString(), ["title"] = title, ["note"] = note, ["position"] = position,
            ["state"] = null, ["checkedAt"] = null,
        });

    /// <summary>
    /// A position for something new at <paramref name="index"/> in <paramref name="ordered"/>; when the neighbours are too
    /// close, all of them are numbered anew (the entries returned) and it gets the place at <paramref name="index"/>.
    /// </summary>
    private static (double Position, List<PushEnvelope> Renumber) Insert<T>(string type, IReadOnlyList<T> ordered, Func<T, double> position, int index, DateTime now)
        where T : SyncEntity
    {
        index = Math.Clamp(index, 0, ordered.Count);
        var a = index > 0 ? position(ordered[index - 1]) : (double?)null;
        var b = index < ordered.Count ? position(ordered[index]) : (double?)null;
        if (a is { } x && b is { } y && Math.Abs(y - x) < MinGap)
        {
            var renumber = ordered.Select((e, i) => (e, pos: (double)(i < index ? i : i + 1)))
                .Where(p => position(p.e) != p.pos)
                .Select(p => Edit(type, p.e, now, new JsonObject { ["position"] = p.pos })).ToList();
            return (index, renumber);
        }
        return ((a, b) switch
        {
            (null, null) => 0,
            ({ } p, null) => p + 1,
            (null, { } q) => q - 1,
            ({ } p, { } q) => (p + q) / 2,
        }, []);
    }

    /// <summary>
    /// Entries that move <paramref name="moved"/> between <paramref name="after"/> and <paramref name="before"/> among
    /// <paramref name="others"/> (in order, without it). Nothing when it stays where it is, unless <paramref name="force"/>.
    /// </summary>
    private static List<PushEnvelope> Place<T>(string type, T moved, double current, IReadOnlyList<T> others, Func<T, double> position,
        Guid? after, Guid? before, DateTime now, bool force = false) where T : SyncEntity
    {
        var index = after is { } a && others.ToList().FindIndex(o => o.Id == a) is >= 0 and var i ? i + 1
            : before is { } b && others.ToList().FindIndex(o => o.Id == b) is >= 0 and var j ? j
            : others.Count;
        var (pos, renumber) = Insert(type, others, position, index, now);
        if (renumber.Count == 0 && pos == current && !force) return [];
        renumber.Add(Edit(type, moved, now, new JsonObject { ["position"] = pos }));
        return renumber;
    }
}
