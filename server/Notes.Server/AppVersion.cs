using System.Globalization;

namespace Notes.Server;

/// <summary>
/// Commit the running image was built from (NOTES_COMMIT/NOTES_COMMIT_TIME, set by the Dockerfile from CI). Every
/// commit on main is a release; without it (local build) the version is "dev".
/// </summary>
public static class AppVersion
{
    /// <summary>Full commit hash, if known.</summary>
    public static string? Commit { get; } = Environment.GetEnvironmentVariable("NOTES_COMMIT") is { Length: > 0 } c ? c : null;

    /// <summary>Short commit hash in the form of the image tag ("sha-4d54262"), or "dev".</summary>
    public static string Label { get; } = Commit is { Length: >= 7 } sha ? $"sha-{sha[..7]}" : "dev";

    /// <summary>When the commit was made.</summary>
    public static DateTimeOffset? CommitTime { get; } =
        DateTimeOffset.TryParse(Environment.GetEnvironmentVariable("NOTES_COMMIT_TIME"), CultureInfo.InvariantCulture, DateTimeStyles.None, out var t)
            ? t
            : null;

    /// <summary>"sha-4d54262 · 02.12.2026 21:04" (local time of the server), or "dev".</summary>
    public static string Display => CommitTime is { } time ? $"{Label} · {time.ToLocalTime():dd.MM.yyyy HH:mm}" : Label;
}
