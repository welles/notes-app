using System.Text.RegularExpressions;
using Microsoft.EntityFrameworkCore;
using Notes.Core.Data;

namespace Notes.Core.Images;

/// <summary>
/// Texts of a module that may refer to uploaded images (e.g. sticky contents), including tombstones and fields the
/// server does not know: anything that looks like a reference keeps its image.
/// </summary>
public interface IImageReferences
{
    IQueryable<string?> Texts(NotesDbContext db);
}

/// <summary>
/// Deletes uploaded images nothing has referred to for <c>minAge</c>. Every run marks the images still in use as fresh,
/// so the time counts from the last run that saw a reference (an image cut out of one sticky may be pasted into another
/// the next day), and a new upload also counts: a device uploads before it pushes the text that uses the image.
/// </summary>
public sealed partial class ImageCleanup(ImageStorage storage, IDbContextFactory<NotesDbContext> dbs, IEnumerable<IImageReferences> sources)
{
    public static readonly TimeSpan MinAge = TimeSpan.FromDays(7);

    // On the raw text rather than through the Markdown parser: keeping an image too long costs nothing.
    [GeneratedRegex("image:([0-9a-f]{64}\\.(?:webp|jpg|png|gif))")] private static partial Regex ReferenceRx();

    public async Task<int> RunAsync(TimeSpan minAge, CancellationToken ct = default)
    {
        storage.DeleteStaleTempFiles(TimeSpan.FromDays(1));
        var used = new HashSet<string>(StringComparer.Ordinal);
        await using (var db = await dbs.CreateDbContextAsync(ct))
        {
            foreach (var source in sources)
            {
                await foreach (var text in source.Texts(db).AsAsyncEnumerable().WithCancellation(ct))
                {
                    if (text is null || !text.Contains("image:", StringComparison.Ordinal)) continue;
                    foreach (Match m in ReferenceRx().Matches(text)) used.Add(m.Groups[1].Value);
                }
            }
        }
        var deleted = 0;
        foreach (var (image, _) in storage.All().ToList())
        {
            if (used.Contains(image.FileName)) storage.Touch(image);
            else if (storage.DeleteIfOlder(image, minAge)) deleted++;
        }
        return deleted;
    }
}
