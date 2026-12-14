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

/// <summary>Body of the AI's work on an idea: the version of the idea the person sees (it must be synced first).</summary>
public sealed record IdeaAssistRequest(long Version);

public sealed record IdeaQuestionsResponse(IReadOnlyList<string> Questions);

public sealed record IdeaAnswersRequest(long Version, IReadOnlyList<IdeaAnswer> Answers);

/// <summary>"Daraus Aufgabe machen": the task's title and, optionally, the context of tasks it goes to (else the default one).</summary>
public sealed record IdeaTaskRequest(string Title, Guid? ContextId = null);

public sealed record IdeaTaskResponse(Guid TaskId);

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

        // Claude's work goes on when the app gives up waiting (a slow answer, a dropped connection): it arrives with the sync.
        app.MapPost("/api/ideas/{id:guid}/arrange", async (Guid id, IdeaAssistRequest request, IdeaWriter writer, IHostApplicationLifetime lifetime) =>
                Result(await writer.ArrangeAsync(id, request.Version, lifetime.ApplicationStopping), Results.NoContent()))
            .WithAssistStatuses()
            .WithName("ArrangeIdea")
            .WithSummary("Claude orders the idea's text into a document (a version of its own by claude, it arrives with the next pull). Takes up to a few minutes. 409: the idea is not at that version (sync first, or it changed meanwhile); 422: empty or too long; 503: no AI or today's cap reached; 502: no usable answer.");

        app.MapPost("/api/ideas/{id:guid}/questions", async (Guid id, IdeaAssistRequest request, IdeaWriter writer, CancellationToken ct) =>
                await writer.QuestionsAsync(id, request.Version, ct) is var (status, questions) && status == IdeaWriteStatus.Done
                    ? Results.Ok(new IdeaQuestionsResponse(questions))
                    : Result(status, Results.NoContent()))
            .Produces<IdeaQuestionsResponse>()
            .WithAssistStatuses()
            .WithName("GetIdeaQuestions")
            .WithSummary("Two to four questions from Claude that take the idea further (nothing is written). Statuses as arrange.");

        app.MapPost("/api/ideas/{id:guid}/answers", async (Guid id, IdeaAnswersRequest request, IdeaWriter writer, IHostApplicationLifetime lifetime) =>
                Result(await writer.AnswerAsync(id, request.Version, request.Answers ?? [], lifetime.ApplicationStopping), Results.NoContent()))
            .WithAssistStatuses()
            .WithName("AnswerIdeaQuestions")
            .WithSummary("Claude writes the answers to its questions into the idea (a version of its own by claude). Answers left empty are skipped; 422 if none is given. Statuses as arrange.");

        app.MapPost("/api/ideas/{id:guid}/task", async (Guid id, IdeaTaskRequest request, IdeasService ideas, CancellationToken ct) =>
                !ideas.TasksAvailable ? Results.StatusCode(StatusCodes.Status503ServiceUnavailable)
                : string.IsNullOrWhiteSpace(request.Title) || request.Title.Trim().Length > IdeasService.MaxTaskTitleLength ? Results.UnprocessableEntity()
                : await ideas.GetAsync(id, ct) is not { DeletedAt: null } ? Results.NotFound()
                : await ideas.MakeTaskAsync(id, request.Title, request.ContextId, SyncAuthor.App, ct) is { } task ? Results.Ok(new IdeaTaskResponse(task))
                : Results.UnprocessableEntity())
            .Produces<IdeaTaskResponse>()
            .Produces(StatusCodes.Status404NotFound)
            .Produces(StatusCodes.Status422UnprocessableEntity)
            .Produces(StatusCodes.Status503ServiceUnavailable)
            .WithTags("Ideas")
            .WithName("MakeTaskFromIdea")
            .WithSummary("\"Daraus Aufgabe machen\": a task (its description links to the idea) in the given or default context of tasks; the idea gets a line linking to the task. Both arrive with the next pull. 404: no such idea; 422: no title, longer than 200 characters, or the line would make the idea too long; 503: no tasks module.");
    }

    private static IResult Result(IdeaWriteStatus status, IResult done) => status switch
    {
        IdeaWriteStatus.Done => done,
        IdeaWriteStatus.NotFound => Results.NotFound(),
        IdeaWriteStatus.Changed => Results.Conflict(),
        IdeaWriteStatus.Unsuitable => Results.UnprocessableEntity(),
        IdeaWriteStatus.Unavailable => Results.StatusCode(StatusCodes.Status503ServiceUnavailable),
        _ => Results.StatusCode(StatusCodes.Status502BadGateway),
    };

    private static RouteHandlerBuilder WithAssistStatuses(this RouteHandlerBuilder route) => route
        .Produces(StatusCodes.Status204NoContent)
        .Produces(StatusCodes.Status404NotFound)
        .Produces(StatusCodes.Status409Conflict)
        .Produces(StatusCodes.Status422UnprocessableEntity)
        .Produces(StatusCodes.Status502BadGateway)
        .Produces(StatusCodes.Status503ServiceUnavailable)
        .WithTags("Ideas");
}
