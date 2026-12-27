using Notes.Core.Web;

namespace Notes.Server.Api;

/// <summary>Preview cards of the links in notes, for the apps (the web UI asks <see cref="LinkPreviewService"/> itself).</summary>
public static class LinkPreviewEndpoint
{
    public static void MapLinkPreviewEndpoint(this IEndpointRouteBuilder app) =>
        app.MapGet("/api/link-preview", async (string url, LinkPreviewService previews, CancellationToken ct) =>
                await previews.GetAsync(url, ct) is { } preview ? Results.Ok(preview) : Results.NotFound())
            .Produces<LinkPreview>()
            .Produces(StatusCodes.Status404NotFound)
            .WithTags("LinkPreview")
            .WithName("GetLinkPreview")
            .WithSummary("Title, description, image (https) and site name of a public web page, for a card under a link; 404 when the page has none or cannot be reached.");
}
