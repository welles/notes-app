using System.ComponentModel;
using System.ComponentModel.DataAnnotations.Schema;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Metadata.Builders;
using Notes.Core.Contexts;
using Notes.Core.Sync;

namespace Notes.Modules.Checklists;

/// <summary>A context of the checklists module ("Privat", "Arbeit", …). Entity type <c>checklists.context</c>.</summary>
[SyncEntityType(TypeName)]
public sealed class ChecklistContext : ContextEntity
{
    public const string TypeName = "checklists.context";

    /// <summary>Fixed, well-known id of the default context "Privat" (clients know it too).</summary>
    public static readonly Guid DefaultId = Guid.Parse("019a0000-0000-7000-8000-000000000301");
}

/// <summary>
/// A template ("Vorlage"): a named list of points in sections, never ticked off itself. Starting it makes a
/// <see cref="ChecklistRun"/>, a copy to tick off. Entity type <c>checklists.template</c>.
/// </summary>
[SyncEntityType(TypeName)]
public sealed class ChecklistTemplate : ContextScopedEntity
{
    public const string TypeName = "checklists.template";

    /// <summary>Trimmed, never empty, at most <see cref="ChecklistLimits.MaxTitleLength"/> characters.</summary>
    public string Title { get; set; } = "";

    /// <summary>Drawn by the AI from the title, sanitised SVG; null = none (yet).</summary>
    public string? Icon { get; set; }

    /// <summary>Manual order within the context (ascending).</summary>
    public double Position { get; set; }

    [NotMapped]
    internal bool IconRejected { get; set; }
}

/// <summary>
/// A run ("Lauf"): a checklist to tick off, copied from a template when it was started (later changes of the template do
/// not reach it) or empty. Closing it deletes it (it goes to the trash). Entity type <c>checklists.run</c>.
/// </summary>
[SyncEntityType(TypeName)]
public sealed class ChecklistRun : ContextScopedEntity
{
    public const string TypeName = "checklists.run";

    /// <summary>The template it was started from (or saved as); null = none. A deleted template counts as none.</summary>
    public Guid? TemplateId { get; set; }

    /// <summary>Trimmed, never empty, at most <see cref="ChecklistLimits.MaxTitleLength"/> characters.</summary>
    public string Title { get; set; } = "";

    /// <summary>Taken from the template on start; sanitised SVG, null = none (yet).</summary>
    public string? Icon { get; set; }

    [NotMapped]
    internal bool IconRejected { get; set; }
}

/// <summary>
/// A section ("Abschnitt") of a template or of a run (exactly one of <see cref="TemplateId"/>, <see cref="RunId"/>). One
/// level only. Not context-scoped: it belongs where its template or run does. Entity type <c>checklists.section</c>.
/// </summary>
[SyncEntityType(TypeName)]
public sealed class ChecklistSection : SyncEntity
{
    public const string TypeName = "checklists.section";

    public Guid? TemplateId { get; set; }

    public Guid? RunId { get; set; }

    /// <summary>In a run: the section of the template it was copied from (or added to); null = none.</summary>
    public Guid? TemplateSectionId { get; set; }

    /// <summary>Trimmed, never empty, at most <see cref="ChecklistLimits.MaxTitleLength"/> characters.</summary>
    public string Title { get; set; } = "";

    /// <summary>Order within the template or run (ascending).</summary>
    public double Position { get; set; }
}

/// <summary>
/// A point ("Punkt") of a template or of a run (exactly one of <see cref="TemplateId"/>, <see cref="RunId"/>). Only points
/// of a run are ticked off (<see cref="State"/>). Entity type <c>checklists.item</c>.
/// </summary>
[SyncEntityType(TypeName)]
public sealed class ChecklistItem : SyncEntity
{
    public const string TypeName = "checklists.item";

    public Guid? TemplateId { get; set; }

    public Guid? RunId { get; set; }

    /// <summary>The section it stands in, null = above the first section. A section that is gone counts as none.</summary>
    public Guid? SectionId { get; set; }

    /// <summary>In a run: the point of the template it was copied from (or taken into it); null = none.</summary>
    public Guid? TemplateItemId { get; set; }

    /// <summary>Trimmed, never empty, at most <see cref="ChecklistLimits.MaxTitleLength"/> characters. Amounts go into the text ("3× T-Shirt").</summary>
    public string Title { get; set; } = "";

    /// <summary>Basic Markdown shown small below the title, null = none.</summary>
    public string? Note { get; set; }

    /// <summary>Order within its section (ascending).</summary>
    public double Position { get; set; }

    /// <summary>Only in a run: null = open, <see cref="ChecklistStates.Done"/>, <see cref="ChecklistStates.Skipped"/>. Unknown values are kept and count as open.</summary>
    public string? State { get; set; }

    /// <summary>When it was last ticked off (done or skipped); null = open.</summary>
    public DateTime? CheckedAt { get; set; }

    /// <summary>Ticked off as done or skipped (unknown states count as open).</summary>
    [NotMapped]
    public bool IsChecked => ChecklistStates.IsChecked(State);
}

/// <summary>
/// The icon of a text of sections and points (<see cref="ChecklistText.IconId"/>): drawn once per text and shared by every
/// template and run, in every context (it holds no content, only a picture for a word). Entity type <c>checklists.icon</c>.
/// </summary>
[SyncEntityType(TypeName)]
public sealed class ChecklistIcon : SyncEntity
{
    public const string TypeName = "checklists.icon";

    /// <summary>The text as first drawn (trimmed); its id is <see cref="ChecklistText.IconId"/> of it.</summary>
    public string Text { get; set; } = "";

    /// <summary>Sanitised SVG; null = to be drawn (again).</summary>
    public string? Icon { get; set; }

    [NotMapped]
    internal bool IconRejected { get; set; }

    /// <summary>The write being applied sets a new text (or creates the entry): only then is the id checked against it.</summary>
    [NotMapped]
    internal bool TextChanged { get; set; }
}

public static class ChecklistLimits
{
    public const int MaxTitleLength = 500;
    public const int MaxNoteLength = 10_000;
}

/// <summary>States of a point of a run (<see cref="ChecklistItem.State"/>).</summary>
public static class ChecklistStates
{
    /// <summary>"Erledigt".</summary>
    public const string Done = "done";

    /// <summary>"Nicht zutreffend": does not apply this time; counts as ticked off.</summary>
    public const string Skipped = "skipped";

    /// <summary>A state this version knows as ticked off; unknown ones count as open.</summary>
    public static bool IsChecked(string? state) => state is Done or Skipped;

    /// <summary>The state as this version shows it (unknown = open, null).</summary>
    public static string? Known(string? state) => IsChecked(state) ? state : null;
}

internal sealed class ChecklistTemplateConfiguration : IEntityTypeConfiguration<ChecklistTemplate>
{
    public void Configure(EntityTypeBuilder<ChecklistTemplate> e)
    {
        e.ToTable("checklists_template");
        e.HasIndex(x => new { x.ContextId, x.DeletedAt });
    }
}

internal sealed class ChecklistRunConfiguration : IEntityTypeConfiguration<ChecklistRun>
{
    public void Configure(EntityTypeBuilder<ChecklistRun> e)
    {
        e.ToTable("checklists_run");
        e.HasIndex(x => new { x.ContextId, x.DeletedAt });
    }
}

internal sealed class ChecklistSectionConfiguration : IEntityTypeConfiguration<ChecklistSection>
{
    public void Configure(EntityTypeBuilder<ChecklistSection> e)
    {
        e.ToTable("checklists_section");
        e.HasIndex(x => x.TemplateId);
        e.HasIndex(x => x.RunId);
    }
}

internal sealed class ChecklistIconConfiguration : IEntityTypeConfiguration<ChecklistIcon>
{
    public void Configure(EntityTypeBuilder<ChecklistIcon> e) => e.ToTable("checklists_icon");
}

internal sealed class ChecklistItemConfiguration : IEntityTypeConfiguration<ChecklistItem>
{
    public void Configure(EntityTypeBuilder<ChecklistItem> e)
    {
        e.ToTable("checklists_item");
        e.HasIndex(x => x.TemplateId);
        e.HasIndex(x => x.RunId);
    }
}

/// <summary><c>data</c> of <c>checklists.context</c> (API documentation).</summary>
[Description("data of entity type checklists.context")]
public sealed record ChecklistContextData(
    Guid Id, DateTime CreatedAt, DateTime ModifiedAt, DateTime? DeletedAt, long Version,
    string Name,
    [property: Description("Optional accent colour. Unknown values must be preserved.")] string? Color,
    double Position) : SyncDataBase(Id, CreatedAt, ModifiedAt, DeletedAt, Version);

/// <summary><c>data</c> of <c>checklists.template</c> (API documentation).</summary>
[Description("data of entity type checklists.template")]
public sealed record ChecklistTemplateData(
    Guid Id, DateTime CreatedAt, DateTime ModifiedAt, DateTime? DeletedAt, long Version,
    [property: Description("checklists.context the template belongs to (not core.context).")] Guid ContextId,
    [property: Description("Required, at most 500 characters, stored trimmed.")] string Title,
    [property: Description("Icon as SVG, same rules as tasks.task icon. Drawn by the server; a write that changes the title clears it (drawn anew) unless it brings a different icon itself.")] string? Icon,
    [property: Description("Manual order within the context, ascending.")] double Position) : SyncDataBase(Id, CreatedAt, ModifiedAt, DeletedAt, Version);

/// <summary><c>data</c> of <c>checklists.run</c> (API documentation).</summary>
[Description("data of entity type checklists.run")]
public sealed record ChecklistRunData(
    Guid Id, DateTime CreatedAt, DateTime ModifiedAt, DateTime? DeletedAt, long Version,
    [property: Description("checklists.context the run belongs to (not core.context).")] Guid ContextId,
    [property: Description("checklists.template it was started from or saved as; null = none. A deleted or unknown template counts as none.")] Guid? TemplateId,
    [property: Description("Required, at most 500 characters, stored trimmed.")] string Title,
    [property: Description("Icon as SVG, same rules as tasks.task icon; taken from the template on start.")] string? Icon) : SyncDataBase(Id, CreatedAt, ModifiedAt, DeletedAt, Version);

/// <summary><c>data</c> of <c>checklists.section</c> (API documentation).</summary>
[Description("data of entity type checklists.section")]
public sealed record ChecklistSectionData(
    Guid Id, DateTime CreatedAt, DateTime ModifiedAt, DateTime? DeletedAt, long Version,
    [property: Description("checklists.template it belongs to; exactly one of templateId and runId is set.")] Guid? TemplateId,
    [property: Description("checklists.run it belongs to; exactly one of templateId and runId is set.")] Guid? RunId,
    [property: Description("Only in a run: the section of the template it corresponds to; null = none.")] Guid? TemplateSectionId,
    [property: Description("Required, at most 500 characters, stored trimmed.")] string Title,
    [property: Description("Order within the template or run, ascending.")] double Position) : SyncDataBase(Id, CreatedAt, ModifiedAt, DeletedAt, Version);

/// <summary><c>data</c> of <c>checklists.item</c> (API documentation).</summary>
[Description("data of entity type checklists.item")]
public sealed record ChecklistItemData(
    Guid Id, DateTime CreatedAt, DateTime ModifiedAt, DateTime? DeletedAt, long Version,
    [property: Description("checklists.template it belongs to; exactly one of templateId and runId is set.")] Guid? TemplateId,
    [property: Description("checklists.run it belongs to; exactly one of templateId and runId is set.")] Guid? RunId,
    [property: Description("checklists.section it stands in; null (or a section that is gone) = above the first section.")] Guid? SectionId,
    [property: Description("Only in a run: the point of the template it corresponds to; null = none.")] Guid? TemplateItemId,
    [property: Description("Required, at most 500 characters, stored trimmed.")] string Title,
    [property: Description("Basic Markdown (as stickies.sticky content), at most 10000 characters; null = none.")] string? Note,
    [property: Description("Order within its section, ascending.")] double Position,
    [property: Description("Only in a run: null = open, \"done\" = done, \"skipped\" = does not apply. Other values must be preserved and count as open.")] string? State,
    [property: Description("When it was last ticked off; null when open.")] DateTime? CheckedAt) : SyncDataBase(Id, CreatedAt, ModifiedAt, DeletedAt, Version);

/// <summary><c>data</c> of <c>checklists.icon</c> (API documentation).</summary>
[Description("data of entity type checklists.icon")]
public sealed record ChecklistIconData(
    Guid Id,
    DateTime CreatedAt, DateTime ModifiedAt, DateTime? DeletedAt, long Version,
    [property: Description("The text it was drawn for (title of a section or point), trimmed. The id must be the UUIDv5 of the normalised text (see api/checklist-icon-ids.json); a write with another id is rejected.")] string Text,
    [property: Description("Icon as SVG, same rules as tasks.task icon. Drawn by the server; set it to null to have it drawn again. A write on an older version keeps the stored icon.")] string? Icon) : SyncDataBase(Id, CreatedAt, ModifiedAt, DeletedAt, Version);
