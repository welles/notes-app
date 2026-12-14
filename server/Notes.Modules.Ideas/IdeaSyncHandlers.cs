using System.Text.Json.Nodes;
using Notes.Core.Ai;
using Notes.Core.Capture;
using Notes.Core.Contexts;
using Notes.Core.Data;
using Notes.Core.Sync;

namespace Notes.Modules.Ideas;

public sealed class IdeaContextSyncHandler() : ContextSyncHandler<IdeaContext>(IdeaContext.DefaultId)
{
    public override Type DataSchema => typeof(IdeaContextData);
}

/// <summary>
/// Last-write-wins without conflict copies: the losing text is kept in the history (<see cref="IdeaRevisions"/>), so
/// nothing is lost and the list does not fill with copies. Icons come from the server: a write on an old copy can
/// neither clear one nor bring back one that was cleared for redrawing, and a new title clears the icon.
/// </summary>
public sealed class IdeaSyncHandler(TimeProvider time) : SyncHandler<Idea>
{
    public const int MaxContentLength = 200_000;

    public override Type DataSchema => typeof(IdeaData);

    protected override string ScopedContextType => IdeaContext.TypeName;

    /// <summary>An idea deleted on an old copy must not come back because its icon was drawn meanwhile.</summary>
    public override bool StaleDeleteByLastWrite => true;

    protected override IReadOnlyCollection<string> Fields { get; } = ["title", "content", "state", "icon", "touchedAt", "assist", IdeaAssist.DoneField, "suggestions", IdeaSuggestions.SetField];

    protected override string? Invalid(Idea e) =>
        e.IconRejected ? "'icon' must be an SVG icon (viewBox 0 0 64 64, basic shapes only, at most 8 KB)." : null;

    protected override void Write(Idea e, JsonObject data)
    {
        data["title"] = e.Title;
        data["content"] = e.Content;
        data["state"] = e.State;
        data["icon"] = e.Icon;
        data["touchedAt"] = JsonFields.Value(e.TouchedAt == default ? e.ModifiedAt : e.TouchedAt);
        data["assist"] = e.Assist is null ? null : new JsonArray([.. IdeaAssist.Of(e.Assist).Select(j => (JsonNode)JsonValue.Create(j))]);
        data["suggestions"] = e.Suggestions is null ? null : new JsonArray([.. IdeaSuggestions.Of(e.Suggestions)]);
    }

    protected override Action<Idea> Parse(JsonObject data) => Parse(data, stored: false, stale: false);

    /// <summary>What is stored was checked when it came in; <c>touchedAt</c> is only taken from there.</summary>
    protected override Action<Idea> ParseStored(JsonObject data)
    {
        var apply = Parse(data, stored: true, stale: false);
        var touched = JsonFields.Has(data, "touchedAt", out var node) ? JsonFields.DateTime(node, "touchedAt") : null;
        return e =>
        {
            apply(e);
            e.Touched = false;
            if (touched is { } t) e.TouchedAt = t;
        };
    }

    /// <summary>
    /// A write not made on the stored version keeps the stored icon unless it renames the idea, and the stored jobs of the
    /// AI (it could not have seen the AI end one).
    /// </summary>
    protected override Action<Idea> ParseStale(JsonObject data)
    {
        var apply = Parse(data, stored: false, stale: true);
        return e =>
        {
            var (title, icon) = (e.Title, e.Icon);
            apply(e);
            e.Stale = true;
            if (e.DeletedAt is not null) return;
            // No title on an old version: it could not have seen the one given meanwhile (by the AI, on another device).
            if (e.Title is null && title is not null) e.Title = title;
            e.IconRejected = false; // its icon is dropped anyway
            e.Icon = e.Title == title ? icon : null;
        };
    }

    private static Action<Idea> Parse(JsonObject data, bool stored, bool stale)
    {
        var hasAssist = JsonFields.Has(data, "assist", out var assistNode);
        var assist = hasAssist ? Assist(assistNode) : null;
        var done = JsonFields.Has(data, IdeaAssist.DoneField, out var doneNode) ? IdeaAssist.Of(Assist(doneNode)).ToArray() : [];
        var hasSuggestions = JsonFields.Has(data, "suggestions", out var suggestionsNode);
        var suggestions = hasSuggestions ? Suggestions(suggestionsNode, stored) : [];
        var setSuggestions = JsonFields.Has(data, IdeaSuggestions.SetField, out var setNode) && setNode is JsonValue sv && sv.TryGetValue<bool>(out var set) && set;
        var hasTitle = JsonFields.Has(data, "title", out var titleNode);
        var title = hasTitle ? Title(titleNode) : null;
        var hasContent = JsonFields.Has(data, "content", out var contentNode);
        var content = hasContent ? Content(contentNode) : "";
        var hasState = JsonFields.Has(data, "state", out var stateNode);
        var state = hasState ? State(stateNode) : null;
        var hasIcon = JsonFields.Has(data, "icon", out var iconNode);
        var icon = hasIcon ? JsonFields.String(iconNode, "icon") is { Length: > 0 } i ? i : null : null;
        var cleanIcon = icon is null || stored ? icon : IconSvg.Sanitize(icon);
        return e =>
        {
            var (oldTitle, oldContent) = (e.Title, e.Content);
            if (hasTitle) e.Title = title;
            if (hasContent) e.Content = content;
            if (hasState) e.State = state;
            var retitled = hasTitle && title != oldTitle;
            if (hasIcon && icon != e.Icon)
            {
                if (icon is not null && cleanIcon is null) e.IconRejected = true;
                else e.Icon = cleanIcon;
            }
            // The icon shows the old title: drawn anew (an app sends the whole idea, the old icon included).
            else if (retitled) e.Icon = null;
            if (retitled || e.Content != oldContent) e.Touched = true;
            // Hints come from the care job; a client only dismisses (it sends what it has, possibly an old list).
            if (hasSuggestions)
                e.Suggestions = stored || setSuggestions ? IdeaSuggestions.Store(suggestions) : IdeaSuggestions.WithDismissals(e.Suggestions, suggestions);
            if (stored)
            {
                if (hasAssist) e.Assist = assist;
                return;
            }
            // The jobs are the creator's wish. Afterwards a write only brings them along (apps send the whole idea, possibly
            // as they had them before the server changed them): only the AI ends one it did, and an edit of what it would
            // change ends that job.
            if (e.Version == 0)
            {
                if (hasAssist && !stale) e.Assist = assist;
                if (e.Title is null && !e.IsArchived) e.Assist = IdeaAssist.With(e.Assist, IdeaAssist.Title);
                return;
            }
            if (done.Length > 0) e.Assist = IdeaAssist.Without(e.Assist, done);
            if (e.Content != oldContent) e.Assist = IdeaAssist.Without(e.Assist, IdeaAssist.Tidy, IdeaAssist.Context);
            if (retitled) e.Assist = IdeaAssist.Without(e.Assist, IdeaAssist.Title);
        };
    }

    /// <summary>
    /// Every new state of title or text becomes (or extends) a version; a change that lost a conflict is kept as one too. A
    /// change not made on the stored version never extends one: the state it replaces stays a version of its own.
    /// </summary>
    public override async Task AppliedAsync(NotesDbContext db, SyncEntity entity, SyncEntity? lost, SyncAuthor author, CancellationToken ct)
    {
        var idea = (Idea)entity;
        var now = SyncTime.Now(time);
        if (idea.Touched || idea.TouchedAt == default)
        {
            idea.TouchedAt = now;
            if (idea.Touched) await IdeaRevisions.RecordAsync(db, idea, author.Name, author.NewVersion || idea.Stale, now, ct);
        }
        (idea.Touched, idea.Stale) = (false, false);
        if (lost is Idea l && !l.IsDeleted && (l.Title != idea.Title || l.Content != idea.Content))
            await IdeaRevisions.RecordLostAsync(db, l, author.Name, now, ct);
    }

    /// <summary>"Umwandeln in …" from an idea: the title becomes the heading, the text stays.</summary>
    protected override CaptureContent Export(Idea e) => new(e.Title, e.Content);

    private static string? Title(JsonNode? node)
    {
        var title = JsonFields.String(node, "title")?.Trim();
        if (string.IsNullOrEmpty(title)) return null;
        return title.Length <= Idea.MaxTitleLength ? title : throw new SyncDataException($"'title' must be at most {Idea.MaxTitleLength} characters.");
    }

    private static string Content(JsonNode? node)
    {
        var content = JsonFields.String(node, "content") ?? "";
        return content.Length <= MaxContentLength ? content : throw new SyncDataException($"'content' must be at most {MaxContentLength} characters.");
    }

    private static string? Assist(JsonNode? node)
    {
        if (node is null) return null;
        if (node is not JsonArray array || array.Count > 10)
            throw new SyncDataException("'assist' must be an array of at most 10 strings.");
        var jobs = array.Select(j => JsonFields.String(j, "assist")).ToList();
        if (jobs.Any(j => j is null || j.Length is 0 or > 50 || !j.All(c => char.IsAsciiLetterOrDigit(c) || c is '.' or '-' or '_')))
            throw new SyncDataException("'assist' entries must be short words (letters, digits, '.', '-', '_').");
        return IdeaAssist.Store(jobs!);
    }

    /// <summary>Stored: only the shape (what passed once stays usable if the limits change).</summary>
    private static List<JsonObject> Suggestions(JsonNode? node, bool stored)
    {
        if (node is null) return [];
        if (stored) return node is JsonArray all ? [.. all.OfType<JsonObject>().Select(h => (JsonObject)h.DeepClone())] : [];
        if (node is not JsonArray array || array.Count > IdeaSuggestions.MaxCount || array.Any(h => h is not JsonObject))
            throw new SyncDataException($"'suggestions' must be an array of at most {IdeaSuggestions.MaxCount} objects.");
        var hints = array.Select(h => (JsonObject)h!.DeepClone()).ToList();
        if (hints.Any(h => IdeaSuggestions.TypeOf(h) is not { Length: > 0 and <= 50 } || IdeaSuggestions.ReasonOf(h) is { Length: > IdeaSuggestions.MaxReasonLength }))
            throw new SyncDataException($"'suggestions' entries need a type (at most 50 characters) and a reason of at most {IdeaSuggestions.MaxReasonLength} characters.");
        return hints;
    }

    private static string? State(JsonNode? node)
    {
        var state = JsonFields.String(node, "state");
        if (string.IsNullOrEmpty(state)) return null;
        return state.Length <= 50 ? state : throw new SyncDataException("'state' must be at most 50 characters.");
    }
}
