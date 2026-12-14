using Microsoft.EntityFrameworkCore;
using Notes.Core.Data;
using Notes.Core.Sync;

namespace Notes.Modules.Ideas;

/// <summary>
/// The history of an idea (<see cref="IdeaRevision"/>), written while a change is applied (same transaction). Like
/// Google Docs: edits of the same author within <see cref="MergeWindow"/> of the version's start are one version; the
/// AI's edits always get their own, so each of them can be undone on its own.
/// </summary>
public static class IdeaRevisions
{
    public static readonly TimeSpan MergeWindow = TimeSpan.FromMinutes(10);

    internal static async Task RecordAsync(NotesDbContext db, Idea idea, string author, CancellationToken ct)
    {
        var at = idea.ModifiedAt;
        var last = await db.Set<IdeaRevision>().Where(r => r.IdeaId == idea.Id)
            .OrderByDescending(r => r.UpdatedAt).ThenByDescending(r => r.CreatedAt).FirstOrDefaultAsync(ct);
        if (last is { Lost: false } && last.Author == author && author != SyncAuthor.Claude
            && at >= last.UpdatedAt && at - last.CreatedAt <= MergeWindow)
        {
            last.Title = idea.Title;
            last.Content = idea.Content;
            last.UpdatedAt = at;
            return;
        }
        db.Add(new IdeaRevision
        {
            Id = Guid.CreateVersion7(), IdeaId = idea.Id, CreatedAt = at, UpdatedAt = at, Author = author, Title = idea.Title, Content = idea.Content,
        });
    }

    /// <summary>A change that lost a conflict: never stored on the idea, so kept here (marked) for it not to be lost.</summary>
    internal static void RecordLost(NotesDbContext db, Idea lost, string author) =>
        db.Add(new IdeaRevision
        {
            Id = Guid.CreateVersion7(), IdeaId = lost.Id, CreatedAt = lost.ModifiedAt, UpdatedAt = lost.ModifiedAt, Author = author, Lost = true,
            Title = lost.Title, Content = lost.Content,
        });
}
