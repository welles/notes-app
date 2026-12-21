using System.Text.Json.Nodes;
using Notes.Core.Ai;
using Notes.Core.Contexts;
using Notes.Core.Sync;

namespace Notes.Modules.Checklists;

public sealed class ChecklistContextSyncHandler() : ContextSyncHandler<ChecklistContext>(ChecklistContext.DefaultId)
{
    public override Type DataSchema => typeof(ChecklistContextData);
}

/// <summary>Reading the fields all checklist types share.</summary>
internal static class ChecklistFields
{
    public const string IconRejected = "'icon' must be an SVG icon (viewBox 0 0 64 64, basic shapes only, at most 8 KB).";

    public static string Title(JsonNode? node, string name = "title")
    {
        var title = JsonFields.String(node, name)?.Trim();
        if (string.IsNullOrEmpty(title)) throw new SyncDataException($"'{name}' must not be empty.");
        if (title.Length > ChecklistLimits.MaxTitleLength) throw new SyncDataException($"'{name}' must be at most {ChecklistLimits.MaxTitleLength} characters.");
        return title;
    }

    public static Guid? OptionalGuid(JsonNode? node, string name) => node is null ? null : JsonFields.Guid(node, name);

    public static string? Id(Guid? id) => id?.ToString();

    /// <summary>
    /// The icon a write brings: null = none, a rejected one is reported by <c>rejected</c>. What is stored was checked when it
    /// came in, so it passes unchanged even if the allowlist has become stricter since.
    /// </summary>
    public static (string? Icon, bool Rejected) Icon(JsonNode? node, bool stored)
    {
        var icon = JsonFields.String(node, "icon") is { Length: > 0 } i ? i : null;
        if (icon is null || stored) return (icon, false);
        var clean = IconSvg.Sanitize(icon);
        return (clean, clean is null);
    }

    public static string Invalid(Guid? templateId, Guid? runId) =>
        templateId is null == runId is null ? "Exactly one of 'templateId' and 'runId' must be set." : "";
}

/// <summary>
/// Last-write-wins. Icons come from the server: a write on an old copy can neither clear one nor bring back one that was
/// cleared for redrawing, and a new title clears the icon (as for tasks).
/// </summary>
public sealed class ChecklistTemplateSyncHandler : SyncHandler<ChecklistTemplate>
{
    public override Type DataSchema => typeof(ChecklistTemplateData);

    protected override string ScopedContextType => ChecklistContext.TypeName;

    /// <summary>A template deleted on an old copy must not come back because its icon was drawn meanwhile.</summary>
    public override bool StaleDeleteByLastWrite => true;

    protected override IReadOnlyCollection<string> Fields { get; } = ["title", "icon", "position"];

    protected override string? Invalid(ChecklistTemplate e) =>
        e.IconRejected ? ChecklistFields.IconRejected : e.Title.Length == 0 ? "'title' is required." : null;

    protected override void Write(ChecklistTemplate e, JsonObject data)
    {
        data["title"] = e.Title;
        data["icon"] = e.Icon;
        data["position"] = e.Position;
    }

    protected override Action<ChecklistTemplate> Parse(JsonObject data) => Parse(data, stored: false);

    protected override Action<ChecklistTemplate> ParseStored(JsonObject data) => Parse(data, stored: true);

    protected override Action<ChecklistTemplate> ParseStale(JsonObject data)
    {
        var apply = Parse(data, stored: false);
        return e =>
        {
            var (title, icon) = (e.Title, e.Icon);
            apply(e);
            if (e.DeletedAt is not null) return;
            e.IconRejected = false; // its icon is dropped anyway
            e.Icon = e.Title == title ? icon : null;
        };
    }

    private static Action<ChecklistTemplate> Parse(JsonObject data, bool stored)
    {
        var hasTitle = JsonFields.Has(data, "title", out var titleNode);
        var title = hasTitle ? ChecklistFields.Title(titleNode) : "";
        var hasIcon = JsonFields.Has(data, "icon", out var iconNode);
        var (icon, rejected) = hasIcon ? ChecklistFields.Icon(iconNode, stored) : (null, false);
        var hasPosition = JsonFields.Has(data, "position", out var positionNode);
        var position = hasPosition && positionNode is not null ? JsonFields.Double(positionNode, "position") : 0;
        return e =>
        {
            var retitled = hasTitle && e.Title.Length > 0 && title != e.Title;
            if (hasTitle) e.Title = title;
            if (hasPosition) e.Position = position;
            if (rejected) e.IconRejected = true;
            else if (hasIcon && icon != e.Icon) e.Icon = icon;
            else if (retitled) e.Icon = null;
        };
    }
}

/// <summary>Last-write-wins; icons as for templates.</summary>
public sealed class ChecklistRunSyncHandler : SyncHandler<ChecklistRun>
{
    public override Type DataSchema => typeof(ChecklistRunData);

    protected override string ScopedContextType => ChecklistContext.TypeName;

    /// <summary>A run closed on an old copy must not come back because its icon was drawn meanwhile.</summary>
    public override bool StaleDeleteByLastWrite => true;

    protected override IReadOnlyCollection<string> Fields { get; } = ["templateId", "title", "icon"];

    protected override string? Invalid(ChecklistRun e) =>
        e.IconRejected ? ChecklistFields.IconRejected : e.Title.Length == 0 ? "'title' is required." : null;

    protected override void Write(ChecklistRun e, JsonObject data)
    {
        data["templateId"] = ChecklistFields.Id(e.TemplateId);
        data["title"] = e.Title;
        data["icon"] = e.Icon;
    }

    protected override Action<ChecklistRun> Parse(JsonObject data) => Parse(data, stored: false);

    protected override Action<ChecklistRun> ParseStored(JsonObject data) => Parse(data, stored: true);

    protected override Action<ChecklistRun> ParseStale(JsonObject data)
    {
        var apply = Parse(data, stored: false);
        return e =>
        {
            var icon = e.Icon;
            apply(e);
            if (e.DeletedAt is not null) return;
            e.IconRejected = false;
            e.Icon = icon; // a run's icon is the template's: a rename keeps it
        };
    }

    private static Action<ChecklistRun> Parse(JsonObject data, bool stored)
    {
        var hasTemplate = JsonFields.Has(data, "templateId", out var templateNode);
        var template = hasTemplate ? ChecklistFields.OptionalGuid(templateNode, "templateId") : null;
        var hasTitle = JsonFields.Has(data, "title", out var titleNode);
        var title = hasTitle ? ChecklistFields.Title(titleNode) : "";
        var hasIcon = JsonFields.Has(data, "icon", out var iconNode);
        var (icon, rejected) = hasIcon ? ChecklistFields.Icon(iconNode, stored) : (null, false);
        return e =>
        {
            if (hasTemplate) e.TemplateId = template;
            if (hasTitle) e.Title = title;
            if (rejected) e.IconRejected = true;
            else if (hasIcon) e.Icon = icon;
        };
    }
}

/// <summary>Last-write-wins, no conflict copies.</summary>
public sealed class ChecklistSectionSyncHandler : SyncHandler<ChecklistSection>
{
    public override Type DataSchema => typeof(ChecklistSectionData);

    protected override IReadOnlyCollection<string> Fields { get; } = ["templateId", "runId", "templateSectionId", "title", "position"];

    protected override string? Invalid(ChecklistSection e) =>
        e.Title.Length == 0 ? "'title' is required." : ChecklistFields.Invalid(e.TemplateId, e.RunId) is { Length: > 0 } invalid ? invalid : null;

    protected override void Write(ChecklistSection e, JsonObject data)
    {
        data["templateId"] = ChecklistFields.Id(e.TemplateId);
        data["runId"] = ChecklistFields.Id(e.RunId);
        data["templateSectionId"] = ChecklistFields.Id(e.TemplateSectionId);
        data["title"] = e.Title;
        data["position"] = e.Position;
    }

    protected override Action<ChecklistSection> Parse(JsonObject data)
    {
        var hasTemplate = JsonFields.Has(data, "templateId", out var templateNode);
        var template = hasTemplate ? ChecklistFields.OptionalGuid(templateNode, "templateId") : null;
        var hasRun = JsonFields.Has(data, "runId", out var runNode);
        var run = hasRun ? ChecklistFields.OptionalGuid(runNode, "runId") : null;
        var hasTemplateSection = JsonFields.Has(data, "templateSectionId", out var templateSectionNode);
        var templateSection = hasTemplateSection ? ChecklistFields.OptionalGuid(templateSectionNode, "templateSectionId") : null;
        var hasTitle = JsonFields.Has(data, "title", out var titleNode);
        var title = hasTitle ? ChecklistFields.Title(titleNode) : "";
        var hasPosition = JsonFields.Has(data, "position", out var positionNode);
        var position = hasPosition && positionNode is not null ? JsonFields.Double(positionNode, "position") : 0;
        return e =>
        {
            if (hasTemplate) e.TemplateId = template;
            if (hasRun) e.RunId = run;
            if (hasTemplateSection) e.TemplateSectionId = templateSection;
            if (hasTitle) e.Title = title;
            if (hasPosition) e.Position = position;
        };
    }
}

/// <summary>Last-write-wins, no conflict copies: points are small, and each is its own entity so ticks on several devices never collide.</summary>
public sealed class ChecklistItemSyncHandler : SyncHandler<ChecklistItem>
{
    public override Type DataSchema => typeof(ChecklistItemData);

    protected override IReadOnlyCollection<string> Fields { get; } =
        ["templateId", "runId", "sectionId", "templateItemId", "title", "note", "position", "state", "checkedAt"];

    protected override string? Invalid(ChecklistItem e) =>
        e.Title.Length == 0 ? "'title' is required." : ChecklistFields.Invalid(e.TemplateId, e.RunId) is { Length: > 0 } invalid ? invalid : null;

    protected override void Write(ChecklistItem e, JsonObject data)
    {
        data["templateId"] = ChecklistFields.Id(e.TemplateId);
        data["runId"] = ChecklistFields.Id(e.RunId);
        data["sectionId"] = ChecklistFields.Id(e.SectionId);
        data["templateItemId"] = ChecklistFields.Id(e.TemplateItemId);
        data["title"] = e.Title;
        data["note"] = e.Note;
        data["position"] = e.Position;
        data["state"] = e.State;
        data["checkedAt"] = JsonFields.Value(e.CheckedAt);
    }

    protected override Action<ChecklistItem> Parse(JsonObject data) => Parse(data, stored: false);

    /// <summary>What is stored was checked when it came in: a later, stricter limit must not lock the point.</summary>
    protected override Action<ChecklistItem> ParseStored(JsonObject data) => Parse(data, stored: true);

    private static Action<ChecklistItem> Parse(JsonObject data, bool stored)
    {
        var hasTemplate = JsonFields.Has(data, "templateId", out var templateNode);
        var template = hasTemplate ? ChecklistFields.OptionalGuid(templateNode, "templateId") : null;
        var hasRun = JsonFields.Has(data, "runId", out var runNode);
        var run = hasRun ? ChecklistFields.OptionalGuid(runNode, "runId") : null;
        var hasSection = JsonFields.Has(data, "sectionId", out var sectionNode);
        var section = hasSection ? ChecklistFields.OptionalGuid(sectionNode, "sectionId") : null;
        var hasTemplateItem = JsonFields.Has(data, "templateItemId", out var templateItemNode);
        var templateItem = hasTemplateItem ? ChecklistFields.OptionalGuid(templateItemNode, "templateItemId") : null;
        var hasTitle = JsonFields.Has(data, "title", out var titleNode);
        var title = hasTitle ? ChecklistFields.Title(titleNode) : "";
        var hasNote = JsonFields.Has(data, "note", out var noteNode);
        var note = hasNote ? Note(noteNode, stored) : null;
        var hasPosition = JsonFields.Has(data, "position", out var positionNode);
        var position = hasPosition && positionNode is not null ? JsonFields.Double(positionNode, "position") : 0;
        var hasState = JsonFields.Has(data, "state", out var stateNode);
        var state = hasState ? JsonFields.String(stateNode, "state") is { Length: > 0 } s ? s : null : null;
        var hasChecked = JsonFields.Has(data, "checkedAt", out var checkedNode);
        var checkedAt = hasChecked ? JsonFields.DateTime(checkedNode, "checkedAt") : null;
        return e =>
        {
            if (hasTemplate) e.TemplateId = template;
            if (hasRun) e.RunId = run;
            if (hasSection) e.SectionId = section;
            if (hasTemplateItem) e.TemplateItemId = templateItem;
            if (hasTitle) e.Title = title;
            if (hasNote) e.Note = note;
            if (hasPosition) e.Position = position;
            if (hasState) e.State = state;
            if (hasChecked) e.CheckedAt = checkedAt;
        };
    }

    private static string? Note(JsonNode? node, bool stored)
    {
        var note = JsonFields.String(node, "note");
        if (!stored && note is { Length: > ChecklistLimits.MaxNoteLength }) throw new SyncDataException($"'note' must be at most {ChecklistLimits.MaxNoteLength} characters.");
        return string.IsNullOrWhiteSpace(note) ? null : note;
    }
}

/// <summary>
/// The icon of a text. Icons come from the server: a write on an old copy keeps the stored icon (it cannot clear a drawn one
/// or bring back one cleared for redrawing). The id must be the text's (<see cref="ChecklistText.IconId"/>), so every device
/// finds the same entity for the same text.
/// </summary>
public sealed class ChecklistIconSyncHandler : SyncHandler<ChecklistIcon>
{
    public override Type DataSchema => typeof(ChecklistIconData);

    protected override IReadOnlyCollection<string> Fields { get; } = ["text", "icon"];

    protected override string? Invalid(ChecklistIcon e) =>
        e.IconRejected ? ChecklistFields.IconRejected
        : e.Text.Length == 0 ? "'text' is required."
        // Only for a new text: a later change of the normalisation must not lock the entries already stored.
        : e.TextChanged && e.Id != ChecklistText.IconId(e.Text) ? "'id' must be the icon id of 'text' (see api/checklist-icon-ids.json)." : null;

    protected override void Write(ChecklistIcon e, JsonObject data)
    {
        data["text"] = e.Text;
        data["icon"] = e.Icon;
    }

    protected override Action<ChecklistIcon> Parse(JsonObject data) => Parse(data, stored: false);

    protected override Action<ChecklistIcon> ParseStored(JsonObject data) => Parse(data, stored: true);

    protected override Action<ChecklistIcon> ParseStale(JsonObject data)
    {
        var apply = Parse(data, stored: false);
        return e =>
        {
            var icon = e.Icon;
            apply(e);
            if (e.DeletedAt is not null) return;
            e.IconRejected = false;
            e.Icon = icon;
        };
    }

    private static Action<ChecklistIcon> Parse(JsonObject data, bool stored)
    {
        var hasText = JsonFields.Has(data, "text", out var textNode);
        var text = hasText ? ChecklistFields.Title(textNode, "text") : "";
        var hasIcon = JsonFields.Has(data, "icon", out var iconNode);
        var (icon, rejected) = hasIcon ? ChecklistFields.Icon(iconNode, stored) : (null, false);
        return e =>
        {
            if (hasText && !stored && text != e.Text) e.TextChanged = true;
            if (hasText) e.Text = text;
            if (rejected) e.IconRejected = true;
            else if (hasIcon) e.Icon = icon;
        };
    }
}
