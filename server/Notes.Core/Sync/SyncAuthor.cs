namespace Notes.Core.Sync;

/// <summary>
/// Who makes the pushes of the current flow, for types that record it (a version history): set by server-side writers
/// that are not the user (the AI). Unset, a push counts as made by its <see cref="PushOrigin"/> (an app or the web).
/// </summary>
public static class SyncAuthor
{
    public const string App = "app";
    public const string Web = "web";
    public const string Claude = "claude";

    private static readonly AsyncLocal<string?> CurrentAuthor = new();

    /// <summary>Set for the current flow, null when the origin decides.</summary>
    public static string? Current => CurrentAuthor.Value;

    /// <summary>The author of a push from <paramref name="origin"/> in the current flow.</summary>
    public static string Of(PushOrigin origin) => Current ?? (origin == PushOrigin.Client ? App : Web);

    /// <summary>Pushes made until the result is disposed count as made by <paramref name="author"/>.</summary>
    public static IDisposable As(string author)
    {
        var before = CurrentAuthor.Value;
        CurrentAuthor.Value = author;
        return new Reset(before);
    }

    private sealed class Reset(string? before) : IDisposable
    {
        public void Dispose() => CurrentAuthor.Value = before;
    }
}
