using Notes.Core.Sync;
using Notes.Modules.Ideas;

namespace Notes.Server.Api;

/// <summary>One version of an idea (<c>GET /api/ideas/{id}/revisions</c>).</summary>
public sealed record IdeaRevisionResponse(
    Guid Id,
    int Seq,
    DateTime CreatedAt,
    DateTime UpdatedAt,
    string Author,
    bool Lost,
    string? Title,
    string Content);

/// <summary>
/// The history of an idea, outside the sync (online only): the apps show it and bring back an old version. Bringing one
/// back is a change of the idea like any other (it reaches the app with the next sync), in a version of its own.
/// </summary>
public static class IdeaEndpoints
{
    public static void MapIdeaEndpoints(this IEndpointRouteBuilder app)
    {
        app.MapGet("/api/ideas/{id:guid}/revisions", async (Guid id, IdeasService ideas, CancellationToken ct) =>
                await ideas.GetAsync(id, ct) is null
                    ? Results.NotFound()
                    : Results.Ok((await ideas.RevisionsAsync(id, ct))
                        .Select(r => new IdeaRevisionResponse(r.Id, r.Seq, r.CreatedAt, r.UpdatedAt, r.Author, r.Lost, r.Title, r.Content)).ToList()))
            .Produces<List<IdeaRevisionResponse>>()
            .Produces(StatusCodes.Status404NotFound)
            .WithTags("Ideas")
            .WithName("GetIdeaRevisions")
            .WithSummary("The versions of an idea, newest first (by seq). author: app, web or claude; lost: a change that lost a conflict (never the idea's text).");

        app.MapPost("/api/ideas/{id:guid}/revisions/{revisionId:guid}/restore", async (Guid id, Guid revisionId, IdeasService ideas, CancellationToken ct) =>
                await ideas.RestoreRevisionAsync(id, revisionId, ct, SyncAuthor.App) ? Results.NoContent() : Results.NotFound())
            .Produces(StatusCodes.Status204NoContent)
            .Produces(StatusCodes.Status404NotFound)
            .WithTags("Ideas")
            .WithName("RestoreIdeaRevision")
            .WithSummary("Brings back a version as a new change of the idea (a version of its own, by the app); it arrives with the next pull.");
    }
}
