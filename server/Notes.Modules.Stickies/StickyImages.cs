using Notes.Core.Data;
using Notes.Core.Images;

namespace Notes.Modules.Stickies;

/// <summary>
/// Sticky contents may show uploaded images. Tombstones count too: an edit from another device can bring a deleted
/// sticky back until the tombstone is purged.
/// </summary>
internal sealed class StickyImages : IImageReferences
{
    public IQueryable<string?> Texts(NotesDbContext db) =>
        db.Set<Sticky>().Select(s => s.Content + "\n" + (s.Title ?? "") + "\n" + (s.ExtraJson ?? ""));
}
