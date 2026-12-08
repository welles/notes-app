using Notes.Core.Data;
using Notes.Core.Images;

namespace Notes.Modules.Tasks;

/// <summary>Task descriptions may show uploaded images.</summary>
internal sealed class TaskImages : IImageReferences
{
    public IQueryable<string?> Markdown(NotesDbContext db) => db.Set<TaskItem>().Where(t => t.DeletedAt == null).Select(t => t.Description);
}
