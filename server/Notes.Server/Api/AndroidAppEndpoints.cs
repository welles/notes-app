using System.Collections.Concurrent;
using System.Security.Cryptography;
using System.Text.Json;

namespace Notes.Server.Api;

/// <summary>Version of an Android app the server brings along.</summary>
/// <param name="VersionCode">Increases with every commit that changed the clients; the app updates to a higher one.</param>
/// <param name="VersionName">Short commit hash of the build.</param>
/// <param name="Size">Size of the APK in bytes.</param>
/// <param name="Sha256">SHA-256 of the APK (lower-case hex).</param>
public sealed record AndroidAppInfo(int VersionCode, string VersionName, long Size, string Sha256);

/// <summary>
/// The Android apps of the image's commit, one folder each in <c>Notes:AndroidAppPath</c> (default <c>android/</c> next
/// to the server): <c>&lt;app&gt;/&lt;app&gt;.apk</c> and <c>&lt;app&gt;/version.json</c>
/// (<c>{"versionCode": 12, "versionName": "a1b2c3d"}</c>), put there by CI. Absent in local builds: then there is no
/// app to offer.
/// </summary>
public sealed class AndroidApps(IConfiguration config, IWebHostEnvironment environment)
{
    /// <summary>Key (path segment, file name) and display name of every app.</summary>
    public static readonly IReadOnlyList<(string Key, string Name)> All = [("stickies", "Stickies"), ("shopping", "Einkauf"), ("tasks", "Aufgaben"), ("ideas", "Ideen"), ("checklists", "Checklisten")];

    public const string VersionName = "version.json";

    private readonly ConcurrentDictionary<string, (DateTime Written, long Length, AndroidAppInfo Info)> _cache = new();

    private string Folder => config["Notes:AndroidAppPath"] is { Length: > 0 } path ? path : Path.Combine(environment.ContentRootPath, "android");

    public static bool IsKnown(string app) => All.Any(a => a.Key == app);

    public static string ApkName(string app) => $"{app}.apk";

    public string ApkPath(string app) => Path.Combine(Folder, app, ApkName(app));

    /// <summary>The app's version, or null when there is none (unknown app, missing or unreadable files).</summary>
    public AndroidAppInfo? Get(string app)
    {
        if (!IsKnown(app)) return null;
        var apk = new FileInfo(ApkPath(app));
        var version = Path.Combine(Folder, app, VersionName);
        if (!apk.Exists || !File.Exists(version)) return null;
        if (_cache.TryGetValue(app, out var c) && c.Written == apk.LastWriteTimeUtc && c.Length == apk.Length) return c.Info;
        try
        {
            using var doc = JsonDocument.Parse(File.ReadAllText(version));
            var root = doc.RootElement;
            using var stream = apk.OpenRead();
            var sha256 = Convert.ToHexStringLower(SHA256.HashData(stream));
            var info = new AndroidAppInfo(root.GetProperty("versionCode").GetInt32(), root.GetProperty("versionName").GetString() ?? "", apk.Length, sha256);
            _cache[app] = (apk.LastWriteTimeUtc, apk.Length, info);
            return info;
        }
        catch (Exception e) when (e is JsonException or KeyNotFoundException or InvalidOperationException or FormatException or IOException
                                     or UnauthorizedAccessException)
        {
            return null;
        }
    }
}

public static class AndroidAppEndpoints
{
    /// <summary>
    /// Each app compares <c>/api/app/&lt;app&gt;</c> with its own version and installs the APK; the web app links the
    /// APKs for the first install. Behind Cloudflare Access like everything else.
    /// </summary>
    public static void MapAndroidAppEndpoints(this IEndpointRouteBuilder app)
    {
        // The single-app routes of the old Notes app (dev.welles.notes, replaced by Stickies): it now sees no update.
        // Kept as deprecated for the API compatibility gate; remove once a server with the per-app routes is deployed.
        app.MapGet("/api/app/android", () => Results.NotFound())
            .Produces<AndroidAppInfo>()
            .Produces(StatusCodes.Status404NotFound)
            .WithTags("App")
            .WithName("GetLegacyAndroidApp")
            .WithSummary("Deprecated: the old Notes app. Always 404; see /api/app/{app}.")
            .AddOpenApiOperationTransformer((op, _, _) => { op.Deprecated = true; return Task.CompletedTask; });
        app.MapGet("/api/app/android/notes.apk", () => Results.NotFound())
            .Produces(StatusCodes.Status200OK, contentType: "application/vnd.android.package-archive")
            .Produces(StatusCodes.Status404NotFound)
            .WithTags("App")
            .WithName("DownloadLegacyAndroidApp")
            .WithSummary("Deprecated: the old Notes app. Always 404; see /api/app/{app}/{file}.")
            .AddOpenApiOperationTransformer((op, _, _) => { op.Deprecated = true; return Task.CompletedTask; });

        // Never cached on the way (Cloudflare caches *.apk by default): a stale APK under a fresh version fails the size
        // and checksum check on every try. The apps also ask with ?v=<sha256>, so a cache in between keys by content.
        app.MapGet("/api/app/{app}", (string app, AndroidApps apps, HttpContext http) =>
            {
                http.Response.Headers.CacheControl = "no-store";
                return apps.Get(app) is { } info ? Results.Ok(info) : Results.NotFound();
            })
            .Produces<AndroidAppInfo>()
            .Produces(StatusCodes.Status404NotFound)
            .WithTags("App")
            .WithName("GetAndroidApp")
            .WithSummary("Version of an Android app (stickies, …) this server brings along; 404 if it has none.");

        app.MapGet("/api/app/{app}/{file}", (string app, string file, AndroidApps apps, HttpContext http) =>
            {
                http.Response.Headers.CacheControl = "no-store";
                return file != AndroidApps.ApkName(app) || apps.Get(app) == null
                    ? Results.NotFound()
                    : Results.File(apps.ApkPath(app), "application/vnd.android.package-archive", file, enableRangeProcessing: true);
            })
            .Produces(StatusCodes.Status200OK, contentType: "application/vnd.android.package-archive")
            .Produces(StatusCodes.Status404NotFound)
            .WithTags("App")
            .WithName("DownloadAndroidApp")
            .WithSummary("The APK of an Android app this server brings along (<app>/<app>.apk).");
    }
}
