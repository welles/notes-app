namespace Notes.Modules.Ideas;

/// <summary>Line-by-line difference between two texts (longest common subsequence), for the history.</summary>
public static class LineDiff
{
    public enum Kind { Same, Added, Removed }

    public readonly record struct Line(Kind Kind, string Text);

    /// <summary>Above this many lines on both sides the whole texts are shown as removed and added (quadratic table).</summary>
    public const int MaxCells = 4_000_000;

    /// <summary>How to get from <paramref name="from"/> to <paramref name="to"/>, in order.</summary>
    public static IReadOnlyList<Line> Compare(string from, string to)
    {
        var a = Split(from);
        var b = Split(to);
        if ((long)a.Length * b.Length > MaxCells)
            return [.. a.Select(l => new Line(Kind.Removed, l)), .. b.Select(l => new Line(Kind.Added, l))];

        // lcs[i, j]: length of the longest common subsequence of a[i..] and b[j..].
        var lcs = new int[a.Length + 1, b.Length + 1];
        for (var i = a.Length - 1; i >= 0; i--)
            for (var j = b.Length - 1; j >= 0; j--)
                lcs[i, j] = a[i] == b[j] ? lcs[i + 1, j + 1] + 1 : Math.Max(lcs[i + 1, j], lcs[i, j + 1]);

        var result = new List<Line>(a.Length + b.Length);
        int x = 0, y = 0;
        while (x < a.Length && y < b.Length)
        {
            if (a[x] == b[y])
            {
                result.Add(new(Kind.Same, a[x]));
                x++;
                y++;
            }
            else if (lcs[x + 1, y] >= lcs[x, y + 1]) result.Add(new(Kind.Removed, a[x++]));
            else result.Add(new(Kind.Added, b[y++]));
        }
        while (x < a.Length) result.Add(new(Kind.Removed, a[x++]));
        while (y < b.Length) result.Add(new(Kind.Added, b[y++]));
        return result;
    }

    private static string[] Split(string text) => text.Length == 0 ? [] : text.Replace("\r\n", "\n").Split('\n');
}
