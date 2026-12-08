using System.Diagnostics.CodeAnalysis;
using System.Text.RegularExpressions;

namespace Notes.Core.Web;

/// <summary>
/// An uploaded image as Markdown refers to it: <c>image:&lt;sha256&gt;.&lt;ext&gt;</c>. The name is the SHA-256 of the file
/// (lowercase hex), so an image never changes and the same picture is stored once.
/// </summary>
public sealed partial record ImageRef(string Sha256, string Extension)
{
    public const string Scheme = "image:";

    /// <summary>File types and their content types; everything else is refused.</summary>
    public static readonly IReadOnlyDictionary<string, string> ContentTypes = new Dictionary<string, string>
    {
        ["webp"] = "image/webp",
        ["jpg"] = "image/jpeg",
        ["png"] = "image/png",
        ["gif"] = "image/gif",
    };

    [GeneratedRegex("^([0-9a-f]{64})\\.(webp|jpg|png|gif)\\z")] private static partial Regex NameRx();

    /// <summary>File name, e.g. <c>ab12….webp</c>.</summary>
    public string FileName => $"{Sha256}.{Extension}";

    /// <summary>Where the server serves it.</summary>
    public string Path => $"/api/images/{FileName}";

    public string ContentType => ContentTypes[Extension];

    public override string ToString() => Scheme + FileName;

    public static bool TryParse(string url, [NotNullWhen(true)] out ImageRef? image) =>
        TryParseFileName(url.StartsWith(Scheme, StringComparison.Ordinal) ? url[Scheme.Length..] : "", out image);

    public static bool TryParseFileName(string name, [NotNullWhen(true)] out ImageRef? image)
    {
        var m = NameRx().Match(name);
        image = m.Success ? new ImageRef(m.Groups[1].Value, m.Groups[2].Value) : null;
        return image is not null;
    }

    /// <summary>All uploaded images a Markdown text refers to.</summary>
    public static IEnumerable<ImageRef> In(string? markdown)
    {
        if (string.IsNullOrEmpty(markdown)) yield break;
        foreach (var block in Markdown.Parse(markdown))
        {
            var inlines = block switch
            {
                Markdown.Heading h => h.Inlines,
                Markdown.ListItem l => l.Inlines,
                Markdown.Line l => l.Inlines,
                _ => [],
            };
            foreach (var image in Images(inlines)) yield return image;
        }
    }

    private static IEnumerable<ImageRef> Images(IEnumerable<Markdown.Inline> inlines)
    {
        foreach (var n in inlines)
        {
            switch (n)
            {
                case Markdown.Image img when TryParse(img.Url, out var r): yield return r; break;
                case Markdown.Styled st: foreach (var r in Images(st.Children)) yield return r; break;
                case Markdown.Link l: foreach (var r in Images(l.Children)) yield return r; break;
            }
        }
    }
}
