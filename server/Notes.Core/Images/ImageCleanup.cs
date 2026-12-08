using Microsoft.EntityFrameworkCore;
using Notes.Core.Data;
using Notes.Core.Web;

namespace Notes.Core.Images;

/// <summary>Markdown of a module that may refer to uploaded images (e.g. sticky contents); only entities that are not deleted.</summary>
public interface IImageReferences
{
    IQueryable<string?> Markdown(NotesDbContext db);
}

/// <summary>
/// Deletes uploaded images nothing refers to any more. Only images older than <c>minAge</c>: a device uploads an image
/// before it pushes the text that uses it, and that push may follow a little later.
/// </summary>
public sealed class ImageCleanup(ImageStorage storage, IDbContextFactory<NotesDbContext> dbs, IEnumerable<IImageReferences> sources)
{
    public static readonly TimeSpan MinAge = TimeSpan.FromDays(7);

    public async Task<int> RunAsync(TimeSpan minAge, CancellationToken ct = default)
    {
        storage.DeleteStaleTempFiles(TimeSpan.FromDays(1));
        var candidates = storage.All().Where(f => DateTime.UtcNow - f.WrittenUtc > minAge).Select(f => f.Image).ToList();
        if (candidates.Count == 0) return 0;
        var used = new HashSet<string>(StringComparer.Ordinal);
        await using (var db = await dbs.CreateDbContextAsync(ct))
        {
            foreach (var source in sources)
            {
                await foreach (var markdown in source.Markdown(db).AsAsyncEnumerable().WithCancellation(ct))
                {
                    if (markdown is null || !markdown.Contains(ImageRef.Scheme, StringComparison.Ordinal)) continue;
                    foreach (var image in ImageRef.In(markdown)) used.Add(image.FileName);
                }
            }
        }
        var deleted = 0;
        foreach (var image in candidates.Where(c => !used.Contains(c.FileName)))
        {
            storage.Delete(image);
            deleted++;
        }
        return deleted;
    }
}
