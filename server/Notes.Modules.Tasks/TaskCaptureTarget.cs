using System.Text.Json.Nodes;
using Microsoft.EntityFrameworkCore;
using Notes.Core.Capture;
using Notes.Core.Data;
using Notes.Core.Web;

namespace Notes.Modules.Tasks;

/// <summary>
/// "Umwandeln in … Aufgabe" and "Daraus Aufgabe machen": the title (else the first line) becomes the task, the rest of the
/// text its description. A new task is open and goes to the end of its list.
/// </summary>
public sealed class TaskCaptureTarget : ICaptureTarget
{
    public string Key => TasksModule.ModuleKey;
    public string DisplayName => "Aufgabe";
    public string EntityType => TaskItem.TypeName;
    public bool ShellCapture => false; // the page has its own field, which reads "P1 Heute …"

    public async Task<JsonObject> CreateDataAsync(NotesDbContext db, CaptureContent content, Guid contextId, CancellationToken ct)
    {
        var text = content.Text.Trim();
        string title, description;
        if (!string.IsNullOrWhiteSpace(content.Title)) (title, description) = (content.Title.Trim(), text);
        else
        {
            var lines = text.Split('\n', 2);
            (title, description) = (Markdown.ToPlainText(lines[0]).Trim(), lines.Length > 1 ? lines[1].Trim() : "");
        }
        if (title.Length == 0) title = "Aufgabe";
        if (title.Length > TaskItem.MaxTitleLength)
        {
            // What does not fit into the title is kept in the description.
            var cut = title[..TaskItem.MaxTitleLength].LastIndexOf(' ') is var space and > 0 ? space : TaskItem.MaxTitleLength;
            description = (title[cut..].Trim() + (description.Length == 0 ? "" : "\n\n" + description)).Trim();
            title = title[..cut].TrimEnd();
        }
        return new JsonObject
        {
            ["title"] = title.Replace('\n', ' '),
            ["description"] = description.Length == 0 ? null : description,
            ["priority"] = null,
            ["position"] = await TasksService.EndPositionAsync(db, contextId, ct),
            ["completedAt"] = null,
            ["icon"] = null,
            ["dueDate"] = null,
            ["input"] = null,
            ["inputPending"] = false,
            ["recurrence"] = null,
            ["reminders"] = TaskReminders.ToJson([]),
        };
    }
}

/// <summary>What a <c>task:</c> link points to, for other modules (e.g. an idea showing the tasks made from it).</summary>
public sealed class TaskLinkTarget(IDbContextFactory<NotesDbContext> dbFactory) : IItemLinkTarget
{
    public string Kind => ItemLink.Task;
    public string EntityType => TaskItem.TypeName;

    public async Task<LinkedItem?> FindAsync(Guid id, CancellationToken ct = default)
    {
        await using var db = await dbFactory.CreateDbContextAsync(ct);
        var task = await db.Set<TaskItem>().AsNoTracking().FirstOrDefaultAsync(t => t.Id == id && t.DeletedAt == null, ct);
        return task is null ? null : new LinkedItem(new ItemLink(Kind, id), task.Title, task.Icon, task.CompletedAt is not null);
    }
}
