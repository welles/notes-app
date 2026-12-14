namespace Notes.Core.Sync;

/// <summary>
/// Who makes a push, for types that record it (a version history; see <see cref="ISyncHandler.AppliedAsync"/>). Passed to
/// <see cref="SyncService.PushAsync"/> by server-side writers that are not the user (the AI); without it, a push counts as
/// made by its <see cref="PushOrigin"/> (an app or the web). <paramref name="NewVersion"/>: the change starts a version of
/// its own instead of extending the author's last one (bringing back an old version).
/// </summary>
public sealed record SyncAuthor(string Name, bool NewVersion = false)
{
    public const string App = "app";
    public const string Web = "web";
    public const string Claude = "claude";

    /// <summary>The author of a push from <paramref name="origin"/> that names none.</summary>
    public static SyncAuthor Of(PushOrigin origin) => new(origin == PushOrigin.Client ? App : Web);
}
