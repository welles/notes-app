using Microsoft.AspNetCore.Http.Features;
using Notes.Core.Images;
using Notes.Core.Web;

namespace Notes.Server.Api;

/// <summary>
/// Uploaded images (Markdown <c>![](image:&lt;sha256&gt;.&lt;ext&gt;)</c>), outside the sync: a client uploads an image before
/// it pushes the text that uses it, other clients fetch it when they show it. Named by content, so never changed.
/// </summary>
public static class ImageEndpoints
{
    public static void MapImageEndpoints(this IEndpointRouteBuilder app)
    {
        app.MapPut("/api/images/{name}", async (string name, HttpContext http, ImageStorage storage, CancellationToken ct) =>
            {
                if (!ImageRef.TryParseFileName(name, out var image)) return Results.NotFound();
                if (http.Request.ContentLength > ImageStorage.MaxBytes) return Results.StatusCode(StatusCodes.Status413PayloadTooLarge);
                if (http.Features.Get<IHttpMaxRequestBodySizeFeature>() is { IsReadOnly: false } limit) limit.MaxRequestBodySize = ImageStorage.MaxBytes + 1;
                return await storage.SaveAsync(image, http.Request.Body, ct) switch
                {
                    ImageSaveResult.Saved => Results.NoContent(),
                    ImageSaveResult.TooLarge => Results.StatusCode(StatusCodes.Status413PayloadTooLarge),
                    ImageSaveResult.HashMismatch => Results.BadRequest(new { error = "hash_mismatch" }),
                    _ => Results.BadRequest(new { error = "type_mismatch" }),
                };
            })
            // The raw file as body, sent with its image content type (others get 415).
            .Accepts<Stream>(ImageRef.ContentTypes.Values.First(), [.. ImageRef.ContentTypes.Values.Skip(1)])
            .AddOpenApiOperationTransformer((op, _, _) =>
            {
                op.RequestBody = new Microsoft.OpenApi.OpenApiRequestBody
                {
                    Required = true,
                    Content = ImageRef.ContentTypes.Values.ToDictionary(t => t, _ => new Microsoft.OpenApi.OpenApiMediaType
                    {
                        Schema = new Microsoft.OpenApi.OpenApiSchema { Type = Microsoft.OpenApi.JsonSchemaType.String, Format = "binary" },
                    }),
                };
                return Task.CompletedTask;
            })
            .Produces(StatusCodes.Status204NoContent)
            .Produces(StatusCodes.Status400BadRequest)
            .Produces(StatusCodes.Status404NotFound)
            .Produces(StatusCodes.Status413PayloadTooLarge)
            .Produces(StatusCodes.Status415UnsupportedMediaType)
            .WithTags("Images")
            .WithName("PutImage")
            .WithSummary("Stores an image under <sha256>.<ext> (webp, jpg, png, gif): the body's SHA-256 and file type must match the name, at most 10 MB. Uploading an existing image again is fine.");

        app.MapGet("/api/images/{name}", (string name, HttpContext http, ImageStorage storage) =>
            {
                if (!ImageRef.TryParseFileName(name, out var image) || !storage.Exists(image)) return Results.NotFound();
                // Private: only behind Cloudflare Access, never in a shared cache on the way.
                http.Response.Headers.CacheControl = "private, max-age=31536000, immutable";
                http.Response.Headers.XContentTypeOptions = "nosniff";
                return Results.File(storage.PathOf(image), image.ContentType);
            })
            .Produces(StatusCodes.Status200OK, contentType: "image/webp")
            .Produces(StatusCodes.Status404NotFound)
            .WithTags("Images")
            .WithName("GetImage")
            .WithSummary("An uploaded image; never changes.");
    }
}
