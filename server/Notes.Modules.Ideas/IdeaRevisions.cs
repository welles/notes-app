using Microsoft.EntityFrameworkCore;
using Notes.Core.Data;
using Notes.Core.Sync;

namespace Notes.Modules.Ideas;

/// <summary>
/// The history of an idea (<see cref="IdeaRevision"/>), written while a change is applied (same transaction). Like
/// Google Docs: edits of the same author within <see cref="MergeWindow"/> of the version's start are one version; the
/// AI's edits always get their own, so each of them can be undone on its own, and so do a restored version and a change
/// not made on the stored version (the state it replaces must not be merged away). Times are the server's: device clocks
/// may be off, and the history must stay in the order it was written.
/// </summary>
public static class IdeaRevisions
{
    public static readonly TimeSpan MergeWindow = TimeSpan.FromMinutes(10);

    internal static async Task RecordAsync(NotesDbContext db, Idea idea, string author, bool newVersion, DateTime at, CancellationToken ct)
    {
        var last = await db.Set<IdeaRevision>().Where(r => r.IdeaId == idea.Id).OrderByDescending(r => r.Seq).FirstOrDefaultAsync(ct);
        if (!newVersion && last is { Lost: false } && last.Author == author && author != SyncAuthor.Claude
            && at - last.CreatedAt <= MergeWindow && !Discards(last.Content, idea.Content))
        {
            last.Title = idea.Title;
            last.Content = idea.Content;
            last.UpdatedAt = at;
            return;
        }
        db.Add(new IdeaRevision
        {
            Id = Guid.CreateVersion7(), IdeaId = idea.Id, Seq = await NextSeqAsync(db, idea.Id, ct), CreatedAt = at, UpdatedAt = at, Author = author, Title = idea.Title, Content = idea.Content,
        });
    }

    /// <summary>A change that lost a conflict: never stored on the idea, so kept here (marked) for it not to be lost.</summary>
    internal static async Task RecordLostAsync(NotesDbContext db, Idea lost, string author, DateTime at, CancellationToken ct) =>
        db.Add(new IdeaRevision
        {
            Id = Guid.CreateVersion7(), IdeaId = lost.Id, Seq = await NextSeqAsync(db, lost.Id, ct), CreatedAt = at, UpdatedAt = at, Author = author, Lost = true,
            Title = lost.Title, Content = lost.Content,
        });

    /// <summary>
    /// The change throws away most of the version's text (everything selected and typed over, or another device of the
    /// same author replacing it): the version is kept as it is instead of being extended.
    /// </summary>
    internal static bool Discards(string before, string after)
    {
        if (before.Length < 20) return false;
        var prefix = 0;
        var max = Math.Min(before.Length, after.Length);
        while (prefix < max && before[prefix] == after[prefix]) prefix++;
        var suffix = 0;
        while (suffix < max - prefix && before[^(suffix + 1)] == after[^(suffix + 1)]) suffix++;
        return before.Length - prefix - suffix > before.Length / 2;
    }

    /// <summary>The next <see cref="IdeaRevision.Seq"/>, counting versions added in this transaction but not saved yet.</summary>
    private static async Task<int> NextSeqAsync(NotesDbContext db, Guid ideaId, CancellationToken ct)
    {
        var stored = await db.Set<IdeaRevision>().Where(r => r.IdeaId == ideaId).MaxAsync(r => (int?)r.Seq, ct) ?? 0;
        var pending = db.Set<IdeaRevision>().Local.Where(r => r.IdeaId == ideaId).Select(r => r.Seq).DefaultIfEmpty(0).Max();
        return Math.Max(stored, pending) + 1;
    }
}
