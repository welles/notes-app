using Notes.Core.Data;
using Notes.Core.Images;

namespace Notes.Modules.Stickies;

/// <summary>Sticky contents may show uploaded images.</summary>
internal sealed class StickyImages : IImageReferences
{
    public IQueryable<string?> Markdown(NotesDbContext db) => db.Set<Sticky>().Where(s => s.DeletedAt == null).Select(s => (string?)s.Content);
}
