using System.Net;
using System.Net.Http.Json;
using System.Security.Cryptography;
using Notes.Server.Api;

namespace Notes.Server.Tests;

public sealed class AndroidAppTests : IDisposable
{
    private readonly string _folder = Directory.CreateTempSubdirectory("notes-android-").FullName;

    private string App(string file) => Path.Combine(Directory.CreateDirectory(Path.Combine(_folder, "stickies")).FullName, file);

    [Fact]
    public async Task Without_app_both_endpoints_are_404()
    {
        await using var factory = new NotesWebFactory(androidAppPath: _folder);
        var http = factory.CreateClient();

        Assert.Equal(HttpStatusCode.NotFound, (await http.GetAsync("/api/app/stickies")).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await http.GetAsync("/api/app/stickies/stickies.apk")).StatusCode);
    }

    [Fact]
    public async Task Serves_version_and_apk()
    {
        var apk = RandomNumberGenerator.GetBytes(5000);
        await File.WriteAllBytesAsync(App("stickies.apk"), apk);
        await File.WriteAllTextAsync(App("version.json"), """{"versionCode": 42, "versionName": "a1b2c3d"}""");
        await using var factory = new NotesWebFactory(androidAppPath: _folder);
        var http = factory.CreateClient();

        var infoResponse = await http.GetAsync("/api/app/stickies");
        Assert.True(infoResponse.Headers.CacheControl?.NoStore);
        var info = await infoResponse.Content.ReadFromJsonAsync<AndroidAppInfo>();
        Assert.Equal(new AndroidAppInfo(42, "a1b2c3d", 5000, Convert.ToHexStringLower(SHA256.HashData(apk))), info);

        var response = await http.GetAsync($"/api/app/stickies/stickies.apk?v={info!.Sha256}");
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        // Not cached on the way (Cloudflare would otherwise hand out an older APK under the same URL).
        Assert.True(response.Headers.CacheControl?.NoStore);
        Assert.Equal("application/vnd.android.package-archive", response.Content.Headers.ContentType?.MediaType);
        Assert.Equal(apk, await response.Content.ReadAsByteArrayAsync());
    }

    [Fact]
    public async Task Web_app_renders_with_download_link()
    {
        await File.WriteAllBytesAsync(App("stickies.apk"), [1, 2, 3]);
        await File.WriteAllTextAsync(App("version.json"), """{"versionCode": 42, "versionName": "a1b2c3d"}""");
        await using var factory = new NotesWebFactory(androidAppPath: _folder);

        var response = await factory.CreateClient().GetAsync("/settings");
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var html = await response.Content.ReadAsStringAsync();
        Assert.Contains($"href=\"/api/app/stickies/stickies.apk?v={Convert.ToHexStringLower(SHA256.HashData([1, 2, 3]))}\"", html);
        Assert.Contains("download=\"stickies.apk\"", html);
        Assert.Contains("a1b2c3d", html);
    }

    [Fact]
    public async Task Unknown_apps_and_files_are_404()
    {
        await File.WriteAllBytesAsync(App("stickies.apk"), [1, 2, 3]);
        await File.WriteAllTextAsync(App("version.json"), """{"versionCode": 42, "versionName": "a1b2c3d"}""");
        await using var factory = new NotesWebFactory(androidAppPath: _folder);
        var http = factory.CreateClient();

        Assert.Equal(HttpStatusCode.NotFound, (await http.GetAsync("/api/app/android")).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await http.GetAsync("/api/app/stickies/version.json")).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await http.GetAsync("/api/app/..%2Fstickies/stickies.apk")).StatusCode);
    }

    [Fact]
    public async Task Each_app_has_its_own_channel()
    {
        var shopping = Directory.CreateDirectory(Path.Combine(_folder, "shopping")).FullName;
        await File.WriteAllBytesAsync(Path.Combine(shopping, "shopping.apk"), [4, 5, 6]);
        await File.WriteAllTextAsync(Path.Combine(shopping, "version.json"), """{"versionCode": 7, "versionName": "b2c3d4e"}""");
        await using var factory = new NotesWebFactory(androidAppPath: _folder);
        var http = factory.CreateClient();

        Assert.Equal(HttpStatusCode.NotFound, (await http.GetAsync("/api/app/stickies")).StatusCode);
        Assert.Equal(7, (await http.GetFromJsonAsync<AndroidAppInfo>("/api/app/shopping"))!.VersionCode);
        Assert.Equal([4, 5, 6], await http.GetByteArrayAsync("/api/app/shopping/shopping.apk"));
        var html = await http.GetStringAsync("/settings");
        Assert.Contains("href=\"/api/app/shopping/shopping.apk?v=", html);
        Assert.Contains("Einkauf", html);
    }

    [Fact]
    public async Task Unreadable_version_counts_as_no_app()
    {
        await File.WriteAllBytesAsync(App("stickies.apk"), [1, 2, 3]);
        await File.WriteAllTextAsync(App("version.json"), "{}");
        await using var factory = new NotesWebFactory(androidAppPath: _folder);

        Assert.Equal(HttpStatusCode.NotFound, (await factory.CreateClient().GetAsync("/api/app/stickies")).StatusCode);
    }

    public void Dispose()
    {
        try { Directory.Delete(_folder, recursive: true); } catch { /* best effort */ }
    }
}
