using Notes.Core.Data;
using Notes.Core.Images;

namespace Notes.Modules.Tasks;

/// <summary>Task descriptions may show uploaded images; tombstones count too (see <c>StickyImages</c>).</summary>
internal sealed class TaskImages : IImageReferences
{
    public IQueryable<string?> Texts(NotesDbContext db) => db.Set<TaskItem>().Select(t => (t.Description ?? "") + "\n" + (t.ExtraJson ?? ""));
}
