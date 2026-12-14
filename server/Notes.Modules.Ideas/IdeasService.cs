using System.Text.Json.Nodes;
using Microsoft.EntityFrameworkCore;
using Notes.Core;
using Notes.Core.Capture;
using Notes.Core.Data;
using Notes.Core.Sync;
using Notes.Core.Web;

namespace Notes.Modules.Ideas;

/// <summary>
/// Idea operations for the web UI. Every write is a push through the generic <see cref="SyncService"/>, so the web uses
/// the same versioning, conflict rules and history as the apps.
/// </summary>
public sealed class IdeasService(IDbContextFactory<NotesDbContext> dbFactory, SyncService sync, TimeProvider time,
    CaptureTargetRegistry targets, EntityActions actions, SyncHandlerRegistry handlers, ItemLinkTargets linkTargets)
{
    /// <summary>Key of the capture target "Daraus Aufgabe machen" uses (the tasks module's).</summary>
    public const string TaskTarget = "tasks";

    /// <summary>"Daraus Aufgabe machen" is there when the tasks module is.</summary>
    public bool TasksAvailable => targets.All.Any(t => t.Key == TaskTarget);

    /// <summary>The context type of tasks (null without the tasks module), for choosing where the task goes.</summary>
    public string? TaskContextType => targets.All.FirstOrDefault(t => t.Key == TaskTarget) is { } t ? handlers.Get(t.EntityType).ContextType : null;

    /// <summary>
    /// "Daraus Aufgabe machen": a task named <paramref name="title"/> whose description links to the idea, in
    /// <paramref name="taskContextId"/> (else the default context of tasks); the idea gets a line linking to the task.
    /// Null if the idea does not exist or there is no tasks module.
    /// </summary>
    public async Task<Guid?> MakeTaskAsync(Guid id, string title, Guid? taskContextId = null, string author = SyncAuthor.Web, CancellationToken ct = default)
    {
        var name = title.Trim().Replace('\n', ' ');
        if (!TasksAvailable || TaskContextType is not { } contextType || name.Length == 0 || name.Length > MaxTaskTitleLength) return null;
        if (await GetAsync(id, ct) is not { DeletedAt: null } idea) return null;
        // No task whose line would not fit into the idea.
        if (Appended(idea.Content, TaskLine(Guid.Empty, name)).Length > IdeaSyncHandler.MaxContentLength) return null;
        var contexts = handlers.GetContextType(contextType);
        var context = taskContextId is { } c && await ContextExistsAsync(contextType, c, ct) ? c : contexts.DefaultId;
        var back = new ItemLink(ItemLink.Idea, id).ToMarkdown(idea.Title ?? ItemLink.TitleFrom(idea.Content));
        var task = await actions.CaptureAsync(new CaptureContent(name, back, new EntityRef(Idea.TypeName, id)), context, TaskTarget, ct);
        var line = TaskLine(task.Id, name);
        // On the newest version, whatever was written meanwhile: only a line is added. Not cancelled once the task exists.
        await sync.PushCurrentAsync(async token =>
        {
            await using var db = await dbFactory.CreateDbContextAsync(token);
            var now = await db.Set<Idea>().AsNoTracking().FirstOrDefaultAsync(i => i.Id == id, token);
            if (now is null) return [];
            var content = Appended(now.Content, line);
            if (now.DeletedAt is not null || content.Length > IdeaSyncHandler.MaxContentLength) return [];
            return [new PushEnvelope(Idea.TypeName, id, now.Version, SyncTime.Now(time), false, new JsonObject { ["content"] = content })];
        }, CancellationToken.None, new SyncAuthor(author));
        return task.Id;
    }

    /// <summary>Longest name of a task made from an idea (tasks allow more, but it is also the text of a line).</summary>
    public const int MaxTaskTitleLength = 200;

    private static string TaskLine(Guid task, string name) => "Aufgabe: " + new ItemLink(ItemLink.Task, task).ToMarkdown(name);

    private static string Appended(string content, string line) => content.TrimEnd() is { Length: > 0 } text ? text + "\n\n" + line : line;

    private async Task<bool> ContextExistsAsync(string contextType, Guid id, CancellationToken ct)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        return await handlers.GetContextType(contextType).FindAsync(db, id, ct) is { IsDeleted: false };
    }

    /// <summary>
    /// "Verknüpfen" (hint <see cref="IdeaSuggestions.Related"/>): each of the two ideas gets a line linking to the other
    /// (unless it links there already), and the hints about the pair are dismissed on both. False if one is gone or a line
    /// does not fit.
    /// </summary>
    public async Task<bool> LinkAsync(Guid id, Guid other, string author = SyncAuthor.Web, CancellationToken ct = default)
    {
        if (id == other) return false;
        var linked = false;
        await sync.PushCurrentAsync(async token =>
        {
            await using var db = await dbFactory.CreateDbContextAsync(token);
            var ideas = await db.Set<Idea>().AsNoTracking().Where(i => (i.Id == id || i.Id == other) && i.DeletedAt == null).ToListAsync(token);
            if (ideas.Count != 2) return [];
            var entries = new List<PushEnvelope>();
            foreach (var idea in ideas)
            {
                var to = ideas.Single(i => i.Id != idea.Id);
                var data = new JsonObject
                {
                    ["suggestions"] = new JsonArray([.. IdeaSuggestions.Dismissed(IdeaSuggestions.Store(IdeaSuggestions.Dismissed(idea.Suggestions, IdeaSuggestions.Related, to.Id)), IdeaSuggestions.Merge, to.Id)]),
                };
                if (!ItemLink.In(idea.Content).Contains(new ItemLink(ItemLink.Idea, to.Id)))
                {
                    var content = Appended(idea.Content, "Siehe auch: " + new ItemLink(ItemLink.Idea, to.Id).ToMarkdown(to.Title ?? ItemLink.TitleFrom(to.Content)));
                    if (content.Length > IdeaSyncHandler.MaxContentLength) return [];
                    data["content"] = content;
                }
                // Only the hints: the idea's own time, so an edit made before it elsewhere (even offline) still wins.
                entries.Add(new PushEnvelope(Idea.TypeName, idea.Id, idea.Version, data.ContainsKey("content") ? SyncTime.Now(time) : idea.ModifiedAt, false, data));
            }
            linked = true;
            return entries;
        }, ct, new SyncAuthor(author));
        return linked;
    }

    /// <summary>
    /// The hints shown at the idea: not dismissed, about another living idea of the same context (others are left out
    /// until the care job drops them).
    /// </summary>
    public async Task<IReadOnlyList<IdeaHint>> HintsAsync(Idea idea, CancellationToken ct = default)
    {
        var hints = IdeaSuggestions.Of(idea.Suggestions)
            .Where(h => IdeaSuggestions.IsShown(IdeaSuggestions.TypeOf(h)) && !IdeaSuggestions.IsDismissed(h) && IdeaSuggestions.IdeaOf(h) is not null)
            .ToList();
        if (hints.Count == 0) return [];
        var ids = hints.Select(h => IdeaSuggestions.IdeaOf(h)!.Value).ToList();
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var others = await db.Set<Idea>().AsNoTracking().Where(i => ids.Contains(i.Id) && i.DeletedAt == null && i.ContextId == idea.ContextId).ToDictionaryAsync(i => i.Id, ct);
        return [.. hints.Select(h => others.TryGetValue(IdeaSuggestions.IdeaOf(h)!.Value, out var other) && !other.IsArchived
            ? new IdeaHint(IdeaSuggestions.TypeOf(h)!, other, IdeaSuggestions.ReasonOf(h)) : null).OfType<IdeaHint>()];
    }

    /// <summary>
    /// Hides the hint of <paramref name="type"/> about <paramref name="other"/> for good (as a client does through the
    /// sync), and its mirror on the other idea (related, merge). Each idea keeps its own time: a hint is no edit.
    /// </summary>
    /// <returns>False if the idea is gone.</returns>
    public async Task<bool> DismissAsync(Guid id, string type, Guid other, string author = SyncAuthor.Web, CancellationToken ct = default)
    {
        var found = false;
        await sync.PushCurrentAsync(async token =>
        {
            await using var db = await dbFactory.CreateDbContextAsync(token);
            var ideas = await db.Set<Idea>().AsNoTracking().Where(i => (i.Id == id || i.Id == other) && i.DeletedAt == null).ToListAsync(token);
            found = ideas.Any(i => i.Id == id);
            var entries = new List<PushEnvelope>();
            foreach (var idea in ideas)
            {
                var (t, about) = idea.Id == id ? (type, other) : (IdeaSuggestions.IsMirrored(type) ? type : null, id);
                if (t is null) continue;
                var next = IdeaSuggestions.Dismissed(idea.Suggestions, t, about);
                if (IdeaSuggestions.Store(next) == IdeaSuggestions.Store(IdeaSuggestions.Of(idea.Suggestions))) continue;
                entries.Add(new PushEnvelope(Idea.TypeName, idea.Id, idea.Version, idea.ModifiedAt, false, new JsonObject { ["suggestions"] = new JsonArray([.. next]) }));
            }
            return entries;
        }, ct, new SyncAuthor(author));
        return found;
    }

    /// <summary>What the links of a text into other modules (tasks …) point to, in order.</summary>
    public Task<IReadOnlyList<LinkedItem>> LinkedItemsAsync(string content, CancellationToken ct = default) =>
        linkTargets.FindAsync(ItemLink.In(content).Where(l => l.Kind != ItemLink.Idea), ct);

    /// <summary>Living ideas of a context, last touched first.</summary>
    public async Task<IReadOnlyList<Idea>> ListLivingAsync(Guid contextId, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var ideas = await db.Set<Idea>().AsNoTracking().Where(i => i.ContextId == contextId && i.DeletedAt == null).ToListAsync(ct);
        return ideas.Where(i => !i.IsArchived).OrderByDescending(i => i.TouchedAt).ThenByDescending(i => i.CreatedAt).ToList();
    }

    /// <summary>Implemented and released ideas of a context, last touched first.</summary>
    public async Task<IReadOnlyList<Idea>> ListArchivedAsync(Guid contextId, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        return await db.Set<Idea>().AsNoTracking()
            .Where(i => i.ContextId == contextId && i.DeletedAt == null && (i.State == IdeaStates.Implemented || i.State == IdeaStates.Released))
            .OrderByDescending(i => i.TouchedAt).ThenByDescending(i => i.CreatedAt).ToListAsync(ct);
    }

    /// <summary>
    /// Ideas to link to ("[["): title or first line contains the query, living ones first, last touched first; not the
    /// idea itself.
    /// </summary>
    public async Task<IReadOnlyList<IdeaChoice>> SearchAsync(string query, Guid except, int max = 8, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        // Only the start of the text: the first line is all a title without one needs.
        var ideas = await db.Set<Idea>().AsNoTracking().Where(i => i.DeletedAt == null && i.Id != except)
            .Select(i => new { i.Id, i.Title, Start = i.Content.Substring(0, 400), i.State, i.TouchedAt, i.CreatedAt }).ToListAsync(ct);
        var q = query.Trim();
        return ideas.Select(i => (i, Title: i.Title ?? ItemLink.TitleFrom(i.Start)))
            .Where(x => q.Length == 0 || x.Title.Contains(q, StringComparison.OrdinalIgnoreCase))
            .OrderBy(x => IdeaStates.IsArchived(x.i.State)).ThenByDescending(x => x.i.TouchedAt).ThenByDescending(x => x.i.CreatedAt)
            .Take(max).Select(x => new IdeaChoice(x.i.Id, x.Title)).ToList();
    }

    /// <summary>
    /// Ideas linked with the given one: those its text links to (in order), then those whose text links to it (last touched
    /// first). Deleted ones are left out.
    /// </summary>
    public async Task<IReadOnlyList<Idea>> LinkedAsync(Guid id, string content, CancellationToken ct = default)
    {
        var to = ItemLink.In(content).Where(l => l.Kind == ItemLink.Idea && l.Id != id).Select(l => l.Id).ToList();
        var key = $"{ItemLink.Idea}:{id:D}";
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var found = await db.Set<Idea>().AsNoTracking()
            .Where(i => i.DeletedAt == null && i.Id != id && (to.Contains(i.Id) || i.Content.Contains(key))).ToListAsync(ct);
        var outgoing = to.Select(t => found.FirstOrDefault(i => i.Id == t)).OfType<Idea>();
        var incoming = found.Where(i => !to.Contains(i.Id) && ItemLink.In(i.Content).Contains(new ItemLink(ItemLink.Idea, id)))
            .OrderByDescending(i => i.TouchedAt);
        return [.. outgoing, .. incoming];
    }

    public async Task<Idea?> GetAsync(Guid id, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        return await db.Set<Idea>().AsNoTracking().FirstOrDefaultAsync(i => i.Id == id, ct);
    }

    /// <summary>A new idea from what was typed: the text only, the title comes later (by hand or from the AI).</summary>
    public async Task<Guid> CaptureAsync(Guid contextId, string text, CancellationToken ct = default)
    {
        var id = Guid.CreateVersion7();
        var now = SyncTime.Now(time);
        await sync.PushAsync([new PushEnvelope(Idea.TypeName, id, null, now, false, new JsonObject
        {
            ["createdAt"] = JsonFields.Value(now),
            ["contextId"] = contextId.ToString(),
            ["title"] = null,
            ["content"] = text.Trim(),
            ["state"] = null,
            ["icon"] = null,
        })], PushOrigin.Local, atomic: true, ct);
        return id;
    }

    /// <summary>
    /// Saves title and text as edited. <paramref name="baseVersion"/> is the version the editor showed; a mismatch is
    /// resolved like a sync conflict (the losing text stays in the history). <paramref name="author"/>: who edits, if
    /// not the user in the web (the AI).
    /// </summary>
    public async Task<PushEntryResult> SaveAsync(Guid id, long baseVersion, string? title, string content, CancellationToken ct = default,
        SyncAuthor? author = null) =>
        await PushAsync(id, baseVersion, new JsonObject { ["title"] = string.IsNullOrWhiteSpace(title) ? null : title.Trim(), ["content"] = content }, ct, author);

    /// <summary>Archives (implemented or released) or brings back (null).</summary>
    public async Task SetStateAsync(Guid id, string? state, CancellationToken ct = default)
    {
        if (await GetAsync(id, ct) is not { } current) return;
        await PushAsync(id, current.Version, new JsonObject { ["state"] = state }, ct);
    }

    /// <summary>Deletes as tombstone (in the trash; undone with <see cref="RestoreAsync"/>).</summary>
    public async Task<bool> DeleteAsync(Guid id, CancellationToken ct = default)
    {
        if (await GetAsync(id, ct) is not { DeletedAt: null } current) return false;
        var result = (await sync.PushAsync([new PushEnvelope(Idea.TypeName, id, current.Version, SyncTime.Now(time), true, null)], PushOrigin.Local, ct: ct)).Results[0];
        // A delete on an older version still wins by last write (StaleDeleteByLastWrite).
        return result.Status == PushStatus.Accepted || result is { Status: PushStatus.Conflict, Winner: ConflictWinner.Client };
    }

    public async Task RestoreAsync(Guid id, CancellationToken ct = default)
    {
        if (await GetAsync(id, ct) is not { } current) return;
        await PushAsync(id, current.Version, [], ct);
    }

    /// <summary>The history of an idea, newest first.</summary>
    public async Task<IReadOnlyList<IdeaRevision>> RevisionsAsync(Guid id, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        return await db.Set<IdeaRevision>().AsNoTracking().Where(r => r.IdeaId == id)
            .OrderByDescending(r => r.Seq).ToListAsync(ct);
    }

    /// <summary>
    /// Brings back an old version as a new change (a version of its own: nothing is wound back), by <paramref name="author"/>
    /// (default: the web). False if there is no such idea or version.
    /// </summary>
    public async Task<bool> RestoreRevisionAsync(Guid id, Guid revisionId, CancellationToken ct = default, string author = SyncAuthor.Web)
    {
        IdeaRevision? revision;
        await using (var db = await dbFactory.CreateDbContextAsync(ct))
            revision = await db.Set<IdeaRevision>().AsNoTracking().FirstOrDefaultAsync(r => r.Id == revisionId && r.IdeaId == id, ct);
        if (revision is null || await GetAsync(id, ct) is not { } current) return false;
        var result = await PushAsync(id, current.Version, new JsonObject { ["title"] = revision.Title, ["content"] = revision.Content }, ct,
            new SyncAuthor(author, NewVersion: true));
        return result.Status != PushStatus.Rejected;
    }

    private async Task<PushEntryResult> PushAsync(Guid id, long baseVersion, JsonObject data, CancellationToken ct, SyncAuthor? author = null) =>
        (await sync.PushAsync([new PushEnvelope(Idea.TypeName, id, baseVersion, SyncTime.Now(time), false, data)], PushOrigin.Local, ct: ct, author: author)).Results[0];
}

/// <summary>"Umwandeln in … Idee": the heading becomes the title, the text the idea.</summary>
public sealed class IdeaCaptureTarget : ICaptureTarget
{
    public string Key => IdeasModule.ModuleKey;
    public string DisplayName => "Idee";
    public string EntityType => Idea.TypeName;
    public bool ShellCapture => false; // the page has its own field

    public Task<JsonObject> CreateDataAsync(NotesDbContext db, CaptureContent content, Guid contextId, CancellationToken ct)
    {
        var title = content.Title?.Trim();
        return Task.FromResult(new JsonObject
        {
            ["title"] = string.IsNullOrEmpty(title) ? null : title.Length > Idea.MaxTitleLength ? title[..Idea.MaxTitleLength] : title,
            ["content"] = content.Text,
            ["state"] = null,
            ["icon"] = null,
        });
    }
}

/// <summary>A hint shown at an idea (<see cref="IdeaSuggestions"/>): its type, the other idea and why.</summary>
public sealed record IdeaHint(string Type, Idea Other, string? Reason);

/// <summary>An idea to link to: its id and the title shown.</summary>
public sealed record IdeaChoice(Guid Id, string Title);
