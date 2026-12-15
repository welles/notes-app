using System.ComponentModel;
using System.ComponentModel.DataAnnotations.Schema;
using System.Text.Json.Nodes;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Metadata.Builders;
using Notes.Core.Contexts;
using Notes.Core.Sync;
using Notes.Core.Trash;
using Notes.Core.Web;

namespace Notes.Modules.Ideas;

/// <summary>A context of the ideas module (mostly "Privat" and "Arbeit"). Entity type <c>ideas.context</c>.</summary>
[SyncEntityType(TypeName)]
public sealed class IdeaContext : ContextEntity
{
    public const string TypeName = "ideas.context";

    /// <summary>Fixed, well-known id of the default context "Privat" (clients know it too).</summary>
    public static readonly Guid DefaultId = Guid.Parse("019a0000-0000-7000-8000-000000000201");
}

/// <summary>
/// An idea: a Markdown document that grows from a half sentence to a spec. Entity type <c>ideas.idea</c>. Never ticked
/// off; it lives until it is implemented or let go (<see cref="State"/>). Every version of its text is kept
/// (<see cref="IdeaRevision"/>).
/// </summary>
[SyncEntityType(TypeName)]
public sealed class Idea : ContextScopedEntity
{
    public const string TypeName = "ideas.idea";

    public const int MaxTitleLength = 500;

    /// <summary>Trimmed, null = none (yet): shown from the first line of <see cref="Content"/>.</summary>
    public string? Title { get; set; }

    /// <summary>Basic Markdown (<see cref="Notes.Core.Web.Markdown"/>), may be empty.</summary>
    public string Content { get; set; } = "";

    /// <summary>Null = lives; <see cref="IdeaStates.Implemented"/> or <see cref="IdeaStates.Released"/> = archived. Unknown values are kept and count as living.</summary>
    public string? State { get; set; }

    /// <summary>Drawn by the AI from the title (<see cref="IdeaIconPainter"/>), sanitised SVG; null = none (yet).</summary>
    public string? Icon { get; set; }

    /// <summary>
    /// What the server's AI still does with the idea (<see cref="IdeaAssist"/>), comma-separated; null = nothing. Set on
    /// creation, ended by the AI or by an edit of what it would change (<see cref="IdeaCaptureReader"/>).
    /// </summary>
    public string? Assist { get; set; }

    /// <summary>
    /// Hints of the AI's care (<see cref="IdeaSuggestions"/>) as stored JSON array, null = none. Replaced by the care job;
    /// a client only dismisses them.
    /// </summary>
    public string? Suggestions { get; set; }

    /// <summary>
    /// Last change of title or text (not of icon, state or context), by the server's clock: the list is ordered by it. Set
    /// by the server, a value sent by a client is ignored.
    /// </summary>
    public DateTime TouchedAt { get; set; }

    /// <summary>The change being applied changes title or text (set while parsing, read by <see cref="IdeaSyncHandler.AppliedAsync"/>).</summary>
    [NotMapped]
    internal bool Touched { get; set; }

    /// <summary>
    /// The change being applied was not made on the stored version (set by <see cref="IdeaSyncHandler"/>): it starts a version
    /// of its own, so the state it replaces is never merged away.
    /// </summary>
    [NotMapped]
    internal bool Stale { get; set; }

    /// <summary>A write brought an icon that is not allowed (not stored).</summary>
    [NotMapped]
    internal bool IconRejected { get; set; }

    /// <summary>The title, else the first line of the text without markup (a link shows as its title).</summary>
    [NotMapped]
    public string DisplayTitle => Title ?? ItemLink.TitleFrom(Content);

    [NotMapped]
    public bool IsArchived => IdeaStates.IsArchived(State);

    /// <summary>
    /// A line that only repeats the title (case and closing punctuation aside), as when the title is the first line:
    /// a preview leaves it out.
    /// </summary>
    public static bool RepeatsTitle(string? title, string line) =>
        title is not null && string.Equals(Bare(title), Bare(line), StringComparison.OrdinalIgnoreCase);

    private static string Bare(string s) => s.Trim().TrimEnd('.', ':', '!', '?', '…').TrimEnd();
}

/// <summary>The jobs of the AI on a freshly captured idea (<see cref="Idea.Assist"/>). Unknown ones are kept and ignored.</summary>
public static class IdeaAssist
{
    /// <summary>A title, once the text is longer than a short line (while there is none).</summary>
    public const string Title = "title";

    /// <summary>Clean up dictation (filler words, slips), once, right after capture.</summary>
    public const string Tidy = "tidy";

    /// <summary>Move it to the context the AI guesses (captured without one, e.g. by Gemini).</summary>
    public const string Context = "context";

    /// <summary>Field of a write by the AI: the jobs it has done (the writer of an idea sets <c>assist</c> only on creation).</summary>
    public const string DoneField = "assistDone";

    public static IReadOnlyList<string> Of(string? stored) =>
        stored is null ? [] : stored.Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);

    public static bool Has(string? stored, string job) => Of(stored).Contains(job);

    /// <summary>Stored form: null when empty, each job once, in order.</summary>
    public static string? Store(IEnumerable<string> jobs) => jobs.Distinct().ToList() is { Count: > 0 } list ? string.Join(',', list) : null;

    public static string? With(string? stored, string job) => Store([.. Of(stored), job]);

    public static string? Without(string? stored, params string[] jobs) => Store(Of(stored).Except(jobs));
}

/// <summary>
/// Hints at an idea (<see cref="Idea.Suggestions"/>): objects with <c>type</c>, <c>ideaId</c> (the other idea),
/// <c>reason</c>, <c>dismissed</c> and (for <see cref="Revisit"/>) <c>day</c>. A hint is known by type and other idea.
/// Unknown types and fields are kept.
/// </summary>
public static class IdeaSuggestions
{
    /// <summary>Kinds written on both ideas of a pair: dismissing one side dismisses the other.</summary>
    public static bool IsMirrored(string? type) => type is Related or Merge;

    /// <summary>Belongs with the other idea: "Verknüpfen" sets links both ways.</summary>
    public const string Related = "related";

    /// <summary>The same idea as the other: "Zusammenführen" lets Claude merge them, the other is let go.</summary>
    public const string Merge = "merge";

    /// <summary>Not touched for long and overtaken by the other: "Loslassen".</summary>
    public const string Release = "release";

    /// <summary>The context's "Idee von früher" of a day (for the widget, not shown as a hint).</summary>
    public const string Revisit = "revisit";

    /// <summary>Field of a write by the care job: <c>suggestions</c> replaces what is stored (otherwise only dismissals are taken).</summary>
    public const string SetField = "suggestionsSet";

    public const int MaxCount = 100;
    public const int MaxReasonLength = 1_000;

    /// <summary>Hints shown at an idea, with a button.</summary>
    public static bool IsShown(string? type) => type is Related or Merge or Release;

    public static List<JsonObject> Of(string? stored)
    {
        if (stored is null) return [];
        try
        {
            return JsonNode.Parse(stored) is JsonArray array ? [.. array.OfType<JsonObject>().Select(o => (JsonObject)o.DeepClone())] : [];
        }
        catch (System.Text.Json.JsonException)
        {
            return [];
        }
    }

    public static string? Store(IEnumerable<JsonObject> hints) =>
        hints.ToList() is { Count: > 0 } list ? new JsonArray([.. list.Select(h => (JsonNode)h.DeepClone())]).ToJsonString() : null;

    public static string? TypeOf(JsonObject hint) => hint["type"] is JsonValue v && v.TryGetValue<string>(out var t) ? t : null;

    public static Guid? IdeaOf(JsonObject hint) => hint["ideaId"] is JsonValue v && v.TryGetValue<string>(out var s) && Guid.TryParse(s, out var g) ? g : null;

    public static string? ReasonOf(JsonObject hint) => hint["reason"] is JsonValue v && v.TryGetValue<string>(out var r) ? r : null;

    public static bool IsDismissed(JsonObject hint) => hint["dismissed"] is JsonValue v && v.TryGetValue<bool>(out var d) && d;

    public static string Key(JsonObject hint) => $"{TypeOf(hint)}|{IdeaOf(hint)}";

    public static JsonObject Hint(string type, Guid other, string? reason) => new()
    {
        ["type"] = type,
        ["ideaId"] = other.ToString(),
        ["reason"] = reason,
    };

    /// <summary>The stored hints with the one of <paramref name="type"/> about <paramref name="other"/> dismissed.</summary>
    public static List<JsonObject> Dismissed(string? stored, string type, Guid other) =>
        [.. Of(stored).Select(h => TypeOf(h) == type && IdeaOf(h) == other ? With(h, dismissed: true) : h)];

    /// <summary><paramref name="stored"/> with the dismissals among <paramref name="sent"/> (what a client may change).</summary>
    public static string? WithDismissals(string? stored, IEnumerable<JsonObject> sent)
    {
        var dismissed = sent.Where(IsDismissed).Select(Key).ToHashSet();
        var hints = Of(stored);
        return dismissed.Count == 0 || !hints.Any(h => !IsDismissed(h) && dismissed.Contains(Key(h)))
            ? stored
            : Store(hints.Select(h => dismissed.Contains(Key(h)) ? With(h, dismissed: true) : h));
    }

    private static JsonObject With(JsonObject hint, bool dismissed)
    {
        var copy = (JsonObject)hint.DeepClone();
        copy["dismissed"] = dismissed;
        return copy;
    }
}

public static class IdeaStates
{
    public const string Implemented = "implemented";
    public const string Released = "released";

    /// <summary>A state this version knows as archived; unknown ones count as living.</summary>
    public static bool IsArchived(string? state) => state is Implemented or Released;

    public static string Label(string? state) => state switch
    {
        Implemented => "Umgesetzt",
        Released => "Losgelassen",
        _ => "",
    };
}

/// <summary>
/// One version of an idea's title and text, outside the sync (the history is a safety net, read online). Edits of one
/// author in quick succession are merged into one version (<see cref="IdeaRevisions.MergeWindow"/>).
/// </summary>
public sealed class IdeaRevision
{
    public Guid Id { get; set; }

    public Guid IdeaId { get; set; }

    /// <summary>Order of the versions of an idea (1, 2, …): written one at a time under the sync's write lock.</summary>
    public int Seq { get; set; }

    /// <summary>When this version started (the first edit merged into it), by the server's clock (device clocks may be off).</summary>
    public DateTime CreatedAt { get; set; }

    /// <summary>The last edit merged into it, by the server's clock.</summary>
    public DateTime UpdatedAt { get; set; }

    /// <summary><see cref="SyncAuthor.App"/>, <see cref="SyncAuthor.Web"/>, <see cref="SyncAuthor.Claude"/>.</summary>
    public string Author { get; set; } = SyncAuthor.Web;

    /// <summary>A change that lost a conflict to an edit made elsewhere: never the idea's text, kept only here.</summary>
    public bool Lost { get; set; }

    public string? Title { get; set; }

    public string Content { get; set; } = "";
}

internal sealed class IdeaConfiguration : IEntityTypeConfiguration<Idea>
{
    public void Configure(EntityTypeBuilder<Idea> e)
    {
        e.ToTable("ideas_idea");
        e.HasIndex(x => new { x.ContextId, x.DeletedAt, x.TouchedAt });
    }
}

internal sealed class IdeaRevisionConfiguration : IEntityTypeConfiguration<IdeaRevision>
{
    public void Configure(EntityTypeBuilder<IdeaRevision> e)
    {
        e.ToTable("ideas_revision");
        e.HasKey(x => x.Id);
        e.HasIndex(x => new { x.IdeaId, x.Seq }).IsUnique();
        // Purging an idea's tombstone takes its history with it.
        e.HasOne<Idea>().WithMany().HasForeignKey(x => x.IdeaId).OnDelete(DeleteBehavior.Cascade);
    }
}

/// <summary><c>data</c> of <c>ideas.context</c> (API documentation).</summary>
[Description("data of entity type ideas.context")]
public sealed record IdeaContextData(
    Guid Id, DateTime CreatedAt, DateTime ModifiedAt, DateTime? DeletedAt, long Version,
    string Name,
    [property: Description("Optional accent colour. Unknown values must be preserved.")] string? Color,
    double Position) : SyncDataBase(Id, CreatedAt, ModifiedAt, DeletedAt, Version);

/// <summary><c>data</c> of <c>ideas.idea</c> (API documentation).</summary>
[Description("data of entity type ideas.idea")]
public sealed record IdeaData(
    Guid Id, DateTime CreatedAt, DateTime ModifiedAt, DateTime? DeletedAt, long Version,
    [property: Description("ideas.context the idea belongs to (not core.context).")] Guid ContextId,
    [property: Description("At most 500 characters, stored trimmed; null = none (shown from the first line of content).")] string? Title,
    [property: Description("Basic Markdown (as stickies.sticky content), may be empty.")] string Content,
    [property: Description("null = lives, \"implemented\" or \"released\" = archived. Other values must be preserved and count as living.")] string? State,
    [property: Description("Icon as SVG, same rules as tasks.task icon. Drawn by the server; a write that changes the title clears it (drawn anew) unless it brings a different icon itself.")] string? Icon,
    [property: Description("Last change of title or content, set by the server (a value sent is ignored). Lists are ordered by it, newest first.")] DateTime TouchedAt,
    [property: Description("What the server's AI still does with the idea, null = nothing: \"title\" (a title once the content is longer than a short line), \"tidy\" (clean up dictation, once, shortly after capture), \"context\" (move it to the context it guesses, shortly after capture). Only taken on creation (\"title\" is added by the server to a new idea without one); afterwards the server ignores a value sent: a write that changes the content ends \"tidy\" and \"context\", one that changes the title ends \"title\". A write on an older version that clears the title keeps the stored one (it could not have seen it). Unknown values must be preserved.")] IReadOnlyList<string>? Assist,
    [property: Description("Hints of the server's AI, null = none. Set by the server; a write from a client only takes the entries it marks dismissed (matched by type and ideaId), everything else it sends is ignored. Types: \"related\" (belongs with ideaId: POST /api/ideas/{id}/link), \"merge\" (the same idea as ideaId: POST /api/ideas/{id}/merge), \"release\" (overtaken by ideaId: set state \"released\"), \"revisit\" (the context's idea of the day for \"Idee von früher\", with day; not shown as a hint). Unknown types and fields must be preserved.")] IReadOnlyList<IdeaSuggestionData>? Suggestions) : SyncDataBase(Id, CreatedAt, ModifiedAt, DeletedAt, Version);

/// <summary>One entry of <c>suggestions</c> of <c>ideas.idea</c> (API documentation).</summary>
[Description("A hint of the server's AI at an idea")]
public sealed record IdeaSuggestionData(
    [property: Description("related, merge, release, revisit; others must be preserved and not shown.")] string Type,
    [property: Description("The other idea the hint is about (for revisit: none).")] Guid? IdeaId,
    [property: Description("Why, one short sentence by the AI.")] string? Reason,
    [property: Description("Set by a client to hide it for good.")] bool? Dismissed,
    [property: Description("revisit: the day (yyyy-MM-dd, UTC) it was chosen.")] string? Day);
