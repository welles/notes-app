using System.Text.Json.Nodes;
using Notes.Core.Ai;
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

/// <summary>One message of a conversation: role <c>user</c> or <c>assistant</c>.</summary>
public sealed record IdeaChatMessage(string Role, string Text);

/// <summary>The conversation so far (kept by the app, never stored), ending with the person's new message.</summary>
public sealed record IdeaChatRequest(IReadOnlyList<IdeaChatMessage> Messages);

/// <summary>"Ins Dokument übernehmen": the conversation and the version of the idea the person sees.</summary>
public sealed record IdeaAdoptRequest(long Version, IReadOnlyList<IdeaChatMessage> Messages);

/// <summary>"Verknüpfen" or "Zusammenführen" from a hint: the other idea (for merging also the version of this one the person sees).</summary>
public sealed record IdeaOtherRequest(Guid IdeaId, long Version = 0);

/// <summary>A hint at an idea: its kind and the other idea it is about.</summary>
public sealed record IdeaHintRequest(string Type, Guid IdeaId);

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

        app.MapPost("/api/ideas/{id:guid}/link", async (Guid id, IdeaOtherRequest request, IdeasService ideas, CancellationToken ct) =>
                await ideas.LinkAsync(id, request.IdeaId, SyncAuthor.App, ct) ? Results.NoContent() : Results.NotFound())
            .Produces(StatusCodes.Status204NoContent)
            .Produces(StatusCodes.Status404NotFound)
            .WithTags("Ideas")
            .WithName("LinkIdeas")
            .WithSummary("\"Verknüpfen\" (hint related): each of the two ideas gets a line linking to the other (unless it already links there), and the hints about the pair are dismissed on both; it arrives with the next pull. 404: one of them is gone, or a line does not fit.");

        app.MapPost("/api/ideas/{id:guid}/dismiss", async (Guid id, IdeaHintRequest request, IdeasService ideas, CancellationToken ct) =>
                await ideas.DismissAsync(id, request.Type, request.IdeaId, SyncAuthor.App, ct) ? Results.NoContent() : Results.NotFound())
            .Produces(StatusCodes.Status204NoContent)
            .Produces(StatusCodes.Status404NotFound)
            .WithTags("Ideas")
            .WithName("DismissIdeaHint")
            .WithSummary("\"Ausblenden\": the hint of type about ideaId is dismissed for good, and its mirror on the other idea (related, merge). Not an edit: each idea keeps its time, so an edit made before elsewhere still wins. It arrives with the next pull. 404: no such idea.");

        app.MapPost("/api/ideas/{id:guid}/merge", async (Guid id, IdeaOtherRequest request, IdeaWriter writer, IHostApplicationLifetime lifetime) =>
                Result(await writer.MergeAsync(id, request.Version, request.IdeaId, lifetime.ApplicationStopping), Results.NoContent()))
            .WithAssistStatuses()
            .WithName("MergeIdeas")
            .WithSummary("\"Zusammenführen\" (hint merge): Claude writes the other idea (ideaId, same context, living) into this one at version; the other is released with a line linking here. Both are versions by claude and arrive with the next pull. 404: either idea gone or archived; 409: either changed meanwhile; 422: different contexts or too long; other statuses as arrange.");

        // The conversation itself is not stored: the app keeps it while it is shown and sends it whole.
        app.MapPost("/api/ideas/{id:guid}/chat", async (Guid id, IdeaChatRequest request, IdeaWriter writer, HttpContext http,
                IHostApplicationLifetime lifetime, ILoggerFactory logs, CancellationToken ct) =>
            {
                if (Messages(request.Messages) is not { } messages) return Results.UnprocessableEntity();
                // An open conversation does not hold up a shutdown.
                using var stop = CancellationTokenSource.CreateLinkedTokenSource(ct, lifetime.ApplicationStopping);
                var (status, answer) = await writer.ChatAsync(id, messages, stop.Token);
                if (answer is null) return Result(status, Results.NoContent());
                await StreamAsync(http, answer, logs.CreateLogger("Notes.Server.Api.IdeaEndpoints"), stop.Token);
                return Results.Empty;
            })
            .Produces(StatusCodes.Status200OK, contentType: "text/event-stream")
            .Produces(StatusCodes.Status404NotFound)
            .Produces(StatusCodes.Status422UnprocessableEntity)
            .Produces(StatusCodes.Status503ServiceUnavailable)
            .WithTags("Ideas")
            .WithName("ChatAboutIdea")
            .WithSummary("Claude answers in a conversation about the idea (with web search), streamed as server-sent events: text {text}, search {query}, source {url, title}, end {reason: done|cut|refused|failed|unavailable}. Nothing is stored or written. The conversation as the app keeps it (role user|assistant, at most 40 messages, the user's at most 10000 characters and Claude's at most 60000), first and last by the user; an assistant message should carry its sources as Markdown links. Comment lines are heartbeats; a stream that ends without an end event failed. 404: no idea; 422: invalid conversation or idea too long; 503: no AI or today's cap reached.");

        app.MapPost("/api/ideas/{id:guid}/chat/adopt", async (Guid id, IdeaAdoptRequest request, IdeaWriter writer, IHostApplicationLifetime lifetime) =>
                Messages(request.Messages) is not { } messages ? Results.UnprocessableEntity()
                    : Result(await writer.AdoptAsync(id, request.Version, messages, lifetime.ApplicationStopping), Results.NoContent()))
            .WithAssistStatuses()
            .WithName("AdoptIdeaChat")
            .WithSummary("\"Ins Dokument übernehmen\": Claude writes what came out of the conversation into the idea (a version of its own by claude). Statuses as arrange; 422 also for an invalid conversation.");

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

    /// <summary>Null if a role is neither user nor assistant.</summary>
    private static IReadOnlyList<ChatMessage>? Messages(IReadOnlyList<IdeaChatMessage>? messages) =>
        messages?.Any(m => m is null || m.Role is not ("user" or "assistant")) != false ? null
            : messages.Select(m => new ChatMessage(m.Role == "user", m.Text ?? "")).ToList();

    /// <summary>
    /// The answer as server-sent events: <c>text</c> {"text"} pieces of Markdown, <c>search</c> {"query"} (may be null),
    /// <c>source</c> {"url","title"}, at last <c>end</c> {"reason": done, cut, refused, failed or unavailable}.
    /// </summary>
    private static async Task StreamAsync(HttpContext http, IAsyncEnumerable<ChatEvent> answer, ILogger log, CancellationToken ct)
    {
        http.Response.ContentType = "text/event-stream";
        http.Response.Headers.CacheControl = "no-cache";
        http.Response.Headers["X-Accel-Buffering"] = "no";
        http.Features.Get<Microsoft.AspNetCore.Http.Features.IHttpResponseBodyFeature>()?.DisableBuffering();
        // Headers at once and a comment every 20 s: Claude may think or search for a while, proxies close silent streams.
        await http.Response.WriteAsync(": ok\n\n", ct);
        await http.Response.Body.FlushAsync(ct);
        var ended = false;
        try
        {
            await using var events = answer.GetAsyncEnumerator(ct);
            var next = events.MoveNextAsync().AsTask();
            var beat = Task.Delay(HeartbeatInterval, ct);
            while (true)
            {
                if (await Task.WhenAny(next, beat) != next)
                {
                    if (ct.IsCancellationRequested)
                    {
                        // The iterator ends on the same token; it may only be disposed once it has.
                        try { await next; } catch (Exception) { }
                        ct.ThrowIfCancellationRequested();
                    }
                    await http.Response.WriteAsync(":\n\n", ct);
                    await http.Response.Body.FlushAsync(ct);
                    beat = Task.Delay(HeartbeatInterval, ct);
                    continue;
                }
                if (!await next) break;
                var e = events.Current;
                next = events.MoveNextAsync().AsTask();
                var (name, data) = e switch
                {
                    ChatEvent.Text t => ("text", new JsonObject { ["text"] = t.Delta }),
                    ChatEvent.Searching q => ("search", new JsonObject { ["query"] = q.Query }),
                    ChatEvent.Source source => ("source", new JsonObject { ["url"] = source.Url, ["title"] = source.Title }),
                    ChatEvent.End end => ("end", new JsonObject { ["reason"] = end.Reason.ToString().ToLowerInvariant() }),
                    _ => (null, null),
                };
                if (name is null) continue;
                ended |= e is ChatEvent.End;
                await http.Response.WriteAsync($"event: {name}\ndata: {data!.ToJsonString()}\n\n", ct);
                await http.Response.Body.FlushAsync(ct);
            }
        }
        catch (Exception ex) when (ex is not OperationCanceledException && !ended && !ct.IsCancellationRequested)
        {
            // The status went out with the first byte: the end of the stream says it failed.
            log.LogWarning(ex, "Conversation about an idea failed");
            try
            {
                await http.Response.WriteAsync("event: end\ndata: {\"reason\":\"failed\"}\n\n", ct);
                await http.Response.Body.FlushAsync(ct);
            }
            catch (Exception) when (!ct.IsCancellationRequested) { /* connection gone too */ }
        }
    }

    private static readonly TimeSpan HeartbeatInterval = TimeSpan.FromSeconds(20);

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
