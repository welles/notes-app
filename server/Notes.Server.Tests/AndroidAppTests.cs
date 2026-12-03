using System.Net;
using System.Net.Http.Json;
using System.Security.Cryptography;
using Notes.Server.Api;

namespace Notes.Server.Tests;

public sealed class AndroidAppTests : IDisposable
{
    private readonly string _folder = Directory.CreateTempSubdirectory("notes-android-").FullName;

    [Fact]
    public async Task Without_app_both_endpoints_are_404()
    {
        await using var factory = new NotesWebFactory(androidAppPath: _folder);
        var http = factory.CreateClient();

        Assert.Equal(HttpStatusCode.NotFound, (await http.GetAsync("/api/app/android")).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await http.GetAsync("/api/app/android/notes.apk")).StatusCode);
    }

    [Fact]
    public async Task Serves_version_and_apk()
    {
        var apk = RandomNumberGenerator.GetBytes(5000);
        await File.WriteAllBytesAsync(Path.Combine(_folder, "notes.apk"), apk);
        await File.WriteAllTextAsync(Path.Combine(_folder, "version.json"), """{"versionCode": 42, "versionName": "a1b2c3d"}""");
        await using var factory = new NotesWebFactory(androidAppPath: _folder);
        var http = factory.CreateClient();

        var info = await http.GetFromJsonAsync<AndroidAppInfo>("/api/app/android");
        Assert.Equal(new AndroidAppInfo(42, "a1b2c3d", 5000, Convert.ToHexStringLower(SHA256.HashData(apk))), info);

        var response = await http.GetAsync("/api/app/android/notes.apk");
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Equal("application/vnd.android.package-archive", response.Content.Headers.ContentType?.MediaType);
        Assert.Equal(apk, await response.Content.ReadAsByteArrayAsync());
    }

    [Fact]
    public async Task Web_app_renders_with_download_link()
    {
        await File.WriteAllBytesAsync(Path.Combine(_folder, "notes.apk"), [1, 2, 3]);
        await File.WriteAllTextAsync(Path.Combine(_folder, "version.json"), """{"versionCode": 42, "versionName": "a1b2c3d"}""");
        await using var factory = new NotesWebFactory(androidAppPath: _folder);

        var response = await factory.CreateClient().GetAsync("/");
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var html = await response.Content.ReadAsStringAsync();
        Assert.Contains("href=\"/api/app/android/notes.apk\"", html);
        Assert.Contains("download=\"notes.apk\"", html);
        Assert.Contains("Android-App (a1b2c3d)", html);
    }

    [Fact]
    public async Task Unreadable_version_counts_as_no_app()
    {
        await File.WriteAllBytesAsync(Path.Combine(_folder, "notes.apk"), [1, 2, 3]);
        await File.WriteAllTextAsync(Path.Combine(_folder, "version.json"), "{}");
        await using var factory = new NotesWebFactory(androidAppPath: _folder);

        Assert.Equal(HttpStatusCode.NotFound, (await factory.CreateClient().GetAsync("/api/app/android")).StatusCode);
    }

    public void Dispose()
    {
        try { Directory.Delete(_folder, recursive: true); } catch { /* best effort */ }
    }
}
