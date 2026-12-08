using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Security.Cryptography;
using System.Text.Json.Nodes;
using Microsoft.Extensions.DependencyInjection;
using Notes.Core.Contexts;
using Notes.Core.Images;
using Notes.Core.Web;

namespace Notes.Server.Tests;

public sealed class ImageTests : IDisposable
{
    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"notes-test-images-{Guid.NewGuid():N}");

    public void Dispose()
    {
        if (Directory.Exists(_folder)) Directory.Delete(_folder, recursive: true);
    }

    private NotesWebFactory Factory() => new(settings: new Dictionary<string, string> { ["Notes:ImagePath"] = _folder });

    /// <summary>A tiny but real PNG (1×1), different per seed.</summary>
    private static byte[] Png(byte seed = 0) =>
    [
        0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13, (byte)'I', (byte)'H', (byte)'D', (byte)'R', 0, 0, 0, 1, 0, 0, 0, 1, 8, 6, 0, 0, 0, seed,
    ];

    private static string NameOf(byte[] bytes, string ext = "png") => $"{Convert.ToHexStringLower(SHA256.HashData(bytes))}.{ext}";

    private static ByteArrayContent Body(byte[] bytes, string type = "image/png") =>
        new(bytes) { Headers = { ContentType = new MediaTypeHeaderValue(type) } };

    [Fact]
    public async Task Uploaded_image_can_be_fetched_and_never_changes()
    {
        await using var factory = Factory();
        var http = factory.CreateClient();
        var png = Png();
        var name = NameOf(png);

        Assert.Equal(HttpStatusCode.NoContent, (await http.PutAsync($"/api/images/{name}", Body(png))).StatusCode);
        Assert.Equal(HttpStatusCode.NoContent, (await http.PutAsync($"/api/images/{name}", Body(png))).StatusCode); // again: fine

        var response = await http.GetAsync($"/api/images/{name}");
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Equal("image/png", response.Content.Headers.ContentType!.MediaType);
        Assert.Contains("immutable", response.Headers.CacheControl!.ToString());
        Assert.True(response.Headers.CacheControl.Private);
        Assert.Equal(png, await response.Content.ReadAsByteArrayAsync());
        Assert.True(File.Exists(Path.Combine(_folder, name[..2], name)));
        Assert.Empty(Directory.EnumerateFiles(Path.Combine(_folder, "tmp")));
    }

    [Fact]
    public async Task Upload_is_refused_when_hash_type_or_name_do_not_fit()
    {
        await using var factory = Factory();
        var http = factory.CreateClient();
        var png = Png();

        var wrongHash = await http.PutAsync($"/api/images/{NameOf(Png(1))}", Body(png));
        Assert.Equal(HttpStatusCode.BadRequest, wrongHash.StatusCode);
        Assert.Contains("hash_mismatch", await wrongHash.Content.ReadAsStringAsync());

        var wrongType = await http.PutAsync($"/api/images/{NameOf(png, "webp")}", Body(png));
        Assert.Equal(HttpStatusCode.BadRequest, wrongType.StatusCode);
        Assert.Contains("type_mismatch", await wrongType.Content.ReadAsStringAsync());

        var html = "<svg onload=alert(1)>"u8.ToArray();
        Assert.Equal(HttpStatusCode.NotFound, (await http.PutAsync($"/api/images/{NameOf(html, "svg")}", Body(html))).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await http.PutAsync("/api/images/..%2Fnotes.png", Body(png))).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await http.PutAsync($"/api/images/{NameOf(png)}%0A", Body(png))).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await http.GetAsync($"/api/images/{NameOf(png)}")).StatusCode);
        Assert.False(Directory.Exists(Path.Combine(_folder, NameOf(png)[..2])));
    }

    [Fact]
    public async Task Upload_over_10_MB_is_refused()
    {
        await using var factory = Factory();
        var big = new byte[ImageStorage.MaxBytes + 1];
        Png().CopyTo(big, 0);
        var response = await factory.CreateClient().PutAsync($"/api/images/{NameOf(big)}", Body(big));
        Assert.Equal(HttpStatusCode.RequestEntityTooLarge, response.StatusCode);
    }

    [Fact]
    public async Task Meta_announces_images()
    {
        await using var factory = Factory();
        var meta = await factory.CreateClient().GetFromJsonAsync<JsonObject>("/api/meta");
        Assert.Contains("images", meta!["capabilities"]!.AsArray().Select(c => c!.GetValue<string>()));
    }

    [Fact]
    public async Task Cleanup_deletes_only_images_nothing_refers_to_even_deleted_ones()
    {
        await using var factory = Factory();
        var http = factory.CreateClient();
        var used = Png(1);
        var unused = Png(2);
        var onDeleted = Png(3);
        foreach (var png in new[] { used, unused, onDeleted }) await http.PutAsync($"/api/images/{NameOf(png)}", Body(png));
        await Push(http, Guid.CreateVersion7(), $"Skizze:\n![x](image:{NameOf(used)})");
        var deletedId = Guid.CreateVersion7();
        var version = await Push(http, deletedId, $"![](image:{NameOf(onDeleted)})");
        await Push(http, deletedId, null, baseVersion: version, deleted: true);

        var cleanup = factory.Services.GetRequiredService<ImageCleanup>();
        Assert.Equal(0, await cleanup.RunAsync(ImageCleanup.MinAge)); // all fresh
        Assert.Equal(1, await cleanup.RunAsync(TimeSpan.Zero));

        Assert.Equal(HttpStatusCode.OK, (await http.GetAsync($"/api/images/{NameOf(used)}")).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await http.GetAsync($"/api/images/{NameOf(unused)}")).StatusCode);
        // A tombstone still refers to its images: an edit from another device can bring the sticky back.
        Assert.Equal(HttpStatusCode.OK, (await http.GetAsync($"/api/images/{NameOf(onDeleted)}")).StatusCode);
    }

    [Fact]
    public async Task Images_in_use_stay_fresh_and_a_new_upload_saves_an_old_image()
    {
        await using var factory = Factory();
        var http = factory.CreateClient();
        var storage = factory.Services.GetRequiredService<ImageStorage>();
        var used = Png(6);
        var reuploaded = Png(7);
        foreach (var png in new[] { used, reuploaded }) await http.PutAsync($"/api/images/{NameOf(png)}", Body(png));
        await Push(http, Guid.CreateVersion7(), $"![](image:{NameOf(used)})");
        var old = DateTime.UtcNow.AddDays(-30);
        foreach (var png in new[] { used, reuploaded })
            File.SetLastWriteTimeUtc(storage.PathOf(ImageRefOf(png)), old);

        await http.PutAsync($"/api/images/{NameOf(reuploaded)}", Body(reuploaded)); // pasted again, text not pushed yet
        Assert.Equal(0, await factory.Services.GetRequiredService<ImageCleanup>().RunAsync(ImageCleanup.MinAge));

        // The run marked the used image fresh: cut out today, it still has 7 days.
        Assert.True(DateTime.UtcNow - File.GetLastWriteTimeUtc(storage.PathOf(ImageRefOf(used))) < TimeSpan.FromMinutes(1));
    }

    [Fact]
    public async Task Unknown_fields_and_the_legacy_title_keep_images()
    {
        await using var factory = Factory();
        var http = factory.CreateClient();
        var inTitle = Png(8);
        var inExtra = Png(9);
        foreach (var png in new[] { inTitle, inExtra }) await http.PutAsync($"/api/images/{NameOf(png)}", Body(png));
        var change = new JsonObject
        {
            ["entityType"] = "stickies.sticky", ["id"] = Guid.CreateVersion7().ToString(), ["baseVersion"] = null,
            ["modifiedAt"] = DateTime.UtcNow.ToString("O"), ["deleted"] = false,
            ["data"] = new JsonObject
            {
                ["contextId"] = Context.DefaultId.ToString(), ["title"] = $"![](image:{NameOf(inTitle)})", ["content"] = "x",
                ["color"] = "yellow", ["pinned"] = false, ["position"] = 1.0, ["attachments"] = new JsonArray($"image:{NameOf(inExtra)}"),
            },
        };
        await http.PostAsJsonAsync("/api/sync/push", new JsonObject { ["changes"] = new JsonArray(change) });

        Assert.Equal(0, await factory.Services.GetRequiredService<ImageCleanup>().RunAsync(TimeSpan.Zero));
    }

    private static ImageRef ImageRefOf(byte[] png) => ImageRef.TryParseFileName(NameOf(png), out var r) ? r : throw new InvalidOperationException();

    [Fact]
    public async Task Task_descriptions_keep_their_images()
    {
        await using var factory = Factory();
        var http = factory.CreateClient();
        var png = Png(4);
        await http.PutAsync($"/api/images/{NameOf(png)}", Body(png));
        var change = new JsonObject
        {
            ["entityType"] = "tasks.task", ["id"] = Guid.CreateVersion7().ToString(), ["baseVersion"] = null,
            ["modifiedAt"] = DateTime.UtcNow.ToString("O"), ["deleted"] = false,
            ["data"] = new JsonObject
            {
                ["contextId"] = Notes.Modules.Tasks.TaskContext.DefaultId.ToString(), ["title"] = "Regal bauen",
                ["description"] = $"Plan: ![](image:{NameOf(png)})", ["priority"] = null, ["position"] = 1.0, ["completedAt"] = null, ["icon"] = null,
            },
        };
        var result = await (await http.PostAsJsonAsync("/api/sync/push", new JsonObject { ["changes"] = new JsonArray(change) })).Content.ReadFromJsonAsync<JsonObject>();
        Assert.Equal("accepted", result!["results"]![0]!["status"]!.GetValue<string>());

        Assert.Equal(0, await factory.Services.GetRequiredService<ImageCleanup>().RunAsync(TimeSpan.Zero));
    }

    [Fact]
    public void Backup_copies_the_images_next_to_the_database_copy()
    {
        var png = Png(5);
        var name = NameOf(png);
        Directory.CreateDirectory(Path.Combine(_folder, "src", name[..2]));
        File.WriteAllBytes(Path.Combine(_folder, "src", name[..2], name), png);
        Directory.CreateDirectory(Path.Combine(_folder, "src", "tmp"));
        File.WriteAllBytes(Path.Combine(_folder, "src", "tmp", "x.part"), png);

        var target = Backup.ImagesTarget(Path.Combine(_folder, "backup-2026-12-08.db"));
        Assert.Equal(Path.Combine(_folder, "backup-2026-12-08-images"), target);
        Assert.Equal(1, Backup.CopyImages(Path.Combine(_folder, "src"), target));
        Assert.Equal(png, File.ReadAllBytes(Path.Combine(target, name[..2], name)));
    }

    [Fact]
    public void Image_references_are_found_in_markdown()
    {
        var a = new string('a', 64);
        var b = new string('b', 64);
        var refs = ImageRef.In($"# Titel\n- ![x](image:{a}.webp)\n**![y](image:{b}.png)** `![z](image:{a}.gif)` ![w](https://example.org/w.png)").ToList();
        Assert.Equal([$"image:{a}.webp", $"image:{b}.png"], refs.Select(r => r.ToString()));
    }

    [Fact]
    public void Images_render_as_img_with_server_path_and_no_referrer()
    {
        var a = new string('a', 64);
        var html = Markdown.ToHtml($"![Skizze \"1\"](image:{a}.webp)\n![](https://example.org/x.png)\n![](javascript:alert(1))");
        Assert.Contains($"<img class=\"md-img\" src=\"/api/images/{a}.webp\" alt=\"Skizze &quot;1&quot;\" loading=\"lazy\" referrerpolicy=\"no-referrer\" />", html);
        Assert.Contains("src=\"https://example.org/x.png\"", html);
        Assert.DoesNotContain("javascript", html.Replace("![](javascript:alert(1))", ""));
    }

    private static async Task<long> Push(HttpClient http, Guid id, string? content, long? baseVersion = null, bool deleted = false)
    {
        var change = new JsonObject
        {
            ["entityType"] = "stickies.sticky", ["id"] = id.ToString(), ["baseVersion"] = baseVersion,
            ["modifiedAt"] = DateTime.UtcNow.ToString("O"), ["deleted"] = deleted,
            ["data"] = deleted ? null : new JsonObject
            {
                ["contextId"] = Context.DefaultId.ToString(), ["title"] = null, ["content"] = content, ["color"] = "yellow", ["pinned"] = false, ["position"] = 1.0,
            },
        };
        var response = await http.PostAsJsonAsync("/api/sync/push", new JsonObject { ["changes"] = new JsonArray(change) });
        var result = (await response.Content.ReadFromJsonAsync<JsonObject>())!["results"]![0]!;
        Assert.Equal("accepted", result["status"]!.GetValue<string>());
        return result["server"]!["version"]!.GetValue<long>();
    }
}
