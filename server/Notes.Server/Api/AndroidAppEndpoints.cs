using System.Security.Cryptography;
using System.Text.Json;

namespace Notes.Server.Api;

/// <summary>Version of the Android app the server brings along.</summary>
/// <param name="VersionCode">Increases with every commit that changed the clients; the app updates to a higher one.</param>
/// <param name="VersionName">Short commit hash of the build.</param>
/// <param name="Size">Size of the APK in bytes.</param>
/// <param name="Sha256">SHA-256 of the APK (lower-case hex).</param>
public sealed record AndroidAppInfo(int VersionCode, string VersionName, long Size, string Sha256);

/// <summary>
/// The Android app of the image's commit: <c>notes.apk</c> and <c>version.json</c>
/// (<c>{"versionCode": 12, "versionName": "a1b2c3d"}</c>) in <c>Notes:AndroidAppPath</c> (default <c>android/</c> next
/// to the server), put there by CI. Absent in local builds: then there is no app to offer.
/// </summary>
public sealed class AndroidAppRelease(IConfiguration config, IWebHostEnvironment environment)
{
    public const string ApkName = "notes.apk";
    public const string VersionName = "version.json";

    private readonly Lock _lock = new();
    private (DateTime Written, long Length, AndroidAppInfo? Info) _cache;

    private string Folder => config["Notes:AndroidAppPath"] is { Length: > 0 } path ? path : Path.Combine(environment.ContentRootPath, "android");

    public string ApkPath => Path.Combine(Folder, ApkName);

    /// <summary>The app's version, or null when there is none (or it cannot be read).</summary>
    public AndroidAppInfo? Get()
    {
        var apk = new FileInfo(ApkPath);
        var version = Path.Combine(Folder, VersionName);
        if (!apk.Exists || !File.Exists(version)) return null;
        lock (_lock)
        {
            if (_cache.Info != null && _cache.Written == apk.LastWriteTimeUtc && _cache.Length == apk.Length) return _cache.Info;
            try
            {
                using var doc = JsonDocument.Parse(File.ReadAllText(version));
                var root = doc.RootElement;
                using var stream = apk.OpenRead();
                var sha256 = Convert.ToHexStringLower(SHA256.HashData(stream));
                var info = new AndroidAppInfo(root.GetProperty("versionCode").GetInt32(), root.GetProperty("versionName").GetString() ?? "", apk.Length, sha256);
                _cache = (apk.LastWriteTimeUtc, apk.Length, info);
                return info;
            }
            catch (Exception e) when (e is JsonException or KeyNotFoundException or InvalidOperationException or FormatException or IOException
                                         or UnauthorizedAccessException)
            {
                return null;
            }
        }
    }
}

public static class AndroidAppEndpoints
{
    /// <summary>
    /// The app compares <c>/api/app/android</c> with its own version and installs the APK; the web app links the APK for
    /// the first install. Both behind Cloudflare Access like everything else.
    /// </summary>
    public static void MapAndroidAppEndpoints(this IEndpointRouteBuilder app)
    {
        app.MapGet("/api/app/android", (AndroidAppRelease release) =>
                release.Get() is { } info ? Results.Ok(info) : Results.NotFound())
            .Produces<AndroidAppInfo>()
            .Produces(StatusCodes.Status404NotFound)
            .WithTags("App")
            .WithName("GetAndroidApp")
            .WithSummary("Version of the Android app this server brings along; 404 if it has none.");

        app.MapGet($"/api/app/android/{AndroidAppRelease.ApkName}", (AndroidAppRelease release) =>
                release.Get() == null
                    ? Results.NotFound()
                    : Results.File(release.ApkPath, "application/vnd.android.package-archive", AndroidAppRelease.ApkName, enableRangeProcessing: true))
            .Produces(StatusCodes.Status200OK, contentType: "application/vnd.android.package-archive")
            .Produces(StatusCodes.Status404NotFound)
            .WithTags("App")
            .WithName("DownloadAndroidApp")
            .WithSummary("The APK of the Android app this server brings along.");
    }
}
